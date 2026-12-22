package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.ArtistCluster
import com.tsf.music.core.mindbeat.BlockCell
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.Clusters
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.MoodCell
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.SkipProfileEntry
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.artistAffinity
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.reasonLine
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.ReasonCode
import com.tsf.music.core.model.SourceSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

private const val NOW = 1_780_000_000_000L

private fun profileWith(vararg artists: Pair<String, Double>): TasteProfile {
    val p = emptyProfile(NOW)
    p.sessionCount = 4
    artists.forEach { (name, w) -> p.artists[name] = AffinityEntry(w, NOW, 5) }
    p.proxy.energyPref.mean = 0.62
    p.proxy.valencePref.mean = 0.48
    return p
}

private fun listen(id: String) = ListenRecord(
    trackId = id,
    artist = "arijit singh",
    title = "Song $id",
    energy = 0.7,
    valence = 0.6,
    sessionId = "s1",
    surface = SourceSurface.USER_QUEUE,
    startedTs = NOW - 10_000L,
    listenedMs = 60_000.0,
    durationMs = 210_000.0,
    completionRatio = 0.9,
    grade = ListenGrade.COMPLETED,
    wasRecommended = false,
    explorationSlot = false,
)

private fun session() = SessionRecord(
    id = "s1",
    startTs = NOW - 60_000L,
    endTs = NOW,
    daypart = BlockName.NIGHT,
    dayKind = DayKind.WEEKDAY,
    trackCount = 2,
    totalListenMs = 120_000.0,
)

private fun controller(
    profile: TasteProfile,
    resolve: (List<String>) -> Int? = { it.size * 2 },
) = TasteController(profile, NOW, listOf(listen("a"), listen("b")), listOf(session()), BlendResolver(resolve))

private fun message(effect: TasteEffect): String = (effect as TasteEffect.Toast).message

private fun JsonElement.obj(): JsonObject = this as JsonObject
private fun JsonElement.arr(): JsonArray = this as JsonArray
private fun JsonElement.text(): String = (this as JsonPrimitive).content
private fun JsonElement.num(): Double = (this as JsonPrimitive).content.toDouble()
private fun JsonElement.intVal(): Int = (this as JsonPrimitive).content.toInt()
private fun JsonElement.longVal(): Long = (this as JsonPrimitive).content.toLong()

class TasteLogicTest {

    @Test
    @DisplayName("F22 · exploration percent matches JS Math.round and display title-case matches word boundaries")
    fun displayFormatting() {
        assertEquals(24, explorationPercent(0.235))
        assertEquals(13, explorationPercent(0.125))
        assertEquals(0, explorationPercent(Double.NaN))
        assertEquals("Arijit Singh", titleCaseDisplay("arijit singh"))
        assertEquals("Hip-Hop", titleCaseDisplay("hip-hop"))
        assertEquals("R&B", titleCaseDisplay("r&b"))
    }

    @Test
    @DisplayName("F22 · Taste DNA rounds halves toward +infinity like JS Math.round")
    fun tasteDnaRoundsHalfUp() {
        val p = emptyProfile(NOW)
        p.artists["tie artist"] = AffinityEntry(0.125, NOW, 1)
        p.genres["tie genre"] = AffinityEntry(0.625, NOW, 1)
        p.proxy.energyPref.mean = 0.125
        p.proxy.valencePref.mean = 0.625

        val dna = buildTasteDna(p, NOW)
        assertEquals(0.13, dna.artists.single().w, 1e-9)
        assertEquals(0.63, dna.genres.single().w, 1e-9)
        assertEquals(0.13, dna.energy, 1e-9)
        assertEquals(0.63, dna.valence, 1e-9)

        val mine = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("A", 0.125)),
            genres = emptyList(),
            energy = 0.125,
            valence = 0.625,
            at = NOW,
        )
        val blend = computeBlend(mine, mine)
        assertEquals(0.13, blend.shared.single().w, 1e-9)
        assertEquals(0.13, blend.energy, 1e-9)
        assertEquals(0.63, blend.valence, 1e-9)
    }

    @Test
    @DisplayName("F22 · non-finite DNA aggregates remain NaN and serialize as JSON null")
    fun tasteDnaNonFiniteSerializesAsNull() {
        val p = emptyProfile(NOW)
        p.artists["a"] = AffinityEntry(0.5, NOW, 1)
        p.proxy.energyPref.mean = Double.NaN
        val dna = buildTasteDna(p, NOW)
        assertTrue(dna.energy.isNaN(), "JS Math.round(NaN) stays NaN until JSON.stringify maps it to null")
        val raw = bytesToUtf8(b64urlToBytes(encodeTasteDna(dna)))
        assertTrue(raw.contains("\"energy\":null"), "JSON payload carries null rather than a fabricated zero")
        assertEquals(0.5, decodeTasteDna(encodeTasteDna(dna))!!.energy, 1e-9, "decode restores the neutral default")
    }

    @Test
    @DisplayName("F22 · DNA share respects the symmetric 3-artist floor and honest failure")
    fun shareDnaHonestFloor() {
        val young = controller(profileWith("a" to 4.0, "b" to 2.0))
        assertEquals(
            "YOUR DNA IS TOO YOUNG TO SHARE — LISTEN A LITTLE FIRST",
            message(young.shareDna()),
        )

        val ready = controller(profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1))
        val effect = ready.shareDna()
        assertTrue(effect is TasteEffect.Share)
        val shared = effect as TasteEffect.Share
        assertEquals("My Taste DNA · TSF Music", shared.title)
        assertNotNull(decodeTasteDna(shared.code))
    }

    @Test
    @DisplayName("F22 · blend reports resolved counts and every distinct honest status")
    fun blendStatuses() {
        val mine = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val theirs = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("Arijit Singh", 3.8), DnaArtist("Coldplay", 1.0), DnaArtist("Pritam", 2.2)),
            genres = listOf(DnaArtist("bollywood", 3.0)),
            energy = 0.4,
            valence = 0.6,
            at = NOW,
        )
        val code = encodeTasteDna(theirs)

        val ok = controller(mine) { 7 }.createBlend(code)
        assertEquals("BLEND CREATED · 7 SONGS · 2 SHARED", message(ok), "candidate count never substituted for resolved count")

        assertEquals("BLEND CREATED · 6 SONGS · 2 SHARED", message(controller(mine) { 6 }.createBlend(code)))
        assertEquals(
            "COULDN'T READ THAT CODE — ASK FOR A FRESH ONE",
            message(controller(mine) { 3 }.createBlend("%%%garbage%%%")),
        )
        assertEquals(
            "COULD NOT SAVE THE BLEND — TRY AGAIN",
            message(controller(mine) { null }.createBlend(code)),
        )
        assertEquals(
            "NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY",
            message(controller(mine) { 0 }.createBlend(code)),
        )
        assertEquals(
            "YOUR DNA IS TOO YOUNG TO BLEND — LISTEN A LITTLE FIRST",
            message(controller(profileWith("a" to 1.0, "b" to 2.0)) { 3 }.createBlend(code)),
        )
        assertEquals(TasteEffect.None, controller(mine).createBlend("   "))
    }

    @Test
    @DisplayName("F22 · only the ok blend toast carries an explicit created signal")
    fun blendCreatedSignal() {
        val mine = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val theirs = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("Arijit Singh", 3.8), DnaArtist("Coldplay", 1.0), DnaArtist("Pritam", 2.2)),
            genres = listOf(DnaArtist("bollywood", 3.0)),
            energy = 0.4,
            valence = 0.6,
            at = NOW,
        )
        val code = encodeTasteDna(theirs)

        assertTrue(controller(mine) { 7 }.createBlend(code).isBlendCreated(), "a created blend reports success")
        assertFalse(controller(mine) { 3 }.createBlend("%%%garbage%%%").isBlendCreated(), "bad code is not a created blend")
        assertFalse(controller(mine) { 0 }.createBlend(code).isBlendCreated(), "nothing resolved is not a created blend")
        assertFalse(controller(mine) { null }.createBlend(code).isBlendCreated(), "resolver failure is not a created blend")
        assertFalse(
            controller(profileWith("a" to 1.0, "b" to 2.0)) { 3 }.createBlend(code).isBlendCreated(),
            "too-young DNA is not a created blend",
        )
        assertFalse(controller(mine).createBlend("   ").isBlendCreated(), "blank code is not a created blend")
    }

    @Test
    @DisplayName("F22 · blend partial marker follows the resolver time budget, not bridge count")
    fun blendPartialFollowsResolverOutcome() {
        val mine = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val theirs = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("Arijit Singh", 3.8), DnaArtist("Coldplay", 1.0), DnaArtist("Pritam", 2.2)),
            genres = listOf(DnaArtist("bollywood", 3.0)),
            energy = 0.4,
            valence = 0.6,
            at = NOW,
        )
        val code = encodeTasteDna(theirs)

        val partialResolver = object : BlendResolver {
            override fun resolve(artistNames: List<String>): Int? = 7
            override fun resolveOutcome(artistNames: List<String>): BlendOutcome =
                BlendOutcome(added = 7, partial = true)
        }
        val timedOut = TasteController(mine, NOW, resolver = partialResolver)
        assertEquals(
            "BLEND CREATED · 7 SONGS · 2 SHARED · PARTIAL (TIME)",
            message(timedOut.createBlend(code)),
        )

        val wideMine = profileWith(
            *(0 until 8).map { "mine$it" to (8.0 - it) }.toTypedArray(),
        )
        val wideTheirs = TasteDna(
            v = 1,
            artists = (0 until 8).map { DnaArtist("theirs$it", 8.0 - it) },
            genres = emptyList(),
            energy = 0.5,
            valence = 0.5,
            at = NOW,
        )
        val wideCode = encodeTasteDna(wideTheirs)
        val completeResolver = object : BlendResolver {
            override fun resolve(artistNames: List<String>): Int? = 6
            override fun resolveOutcome(artistNames: List<String>): BlendOutcome =
                BlendOutcome(added = 6, partial = false)
        }
        val complete = TasteController(wideMine, NOW, resolver = completeResolver)
        assertEquals(
            "BLEND CREATED · 6 SONGS · 0 SHARED",
            message(complete.createBlend(wideCode)),
            "bridge count above BRIDGE_PER_SIDE does not fabricate a time-partial blend",
        )
    }

    @Test
    @DisplayName("F22 · blend resolver failure is an honest BLEND FAILED toast, never a crash")
    fun blendResolverFailureIsReported() {
        val mine = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val theirs = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("Arijit Singh", 3.8), DnaArtist("Coldplay", 1.0), DnaArtist("Pritam", 2.2)),
            genres = emptyList(),
            energy = 0.4,
            valence = 0.6,
            at = NOW,
        )
        val failing = TasteController(mine, NOW, resolver = BlendResolver {
            throw IllegalStateException("resolver exploded")
        })
        assertEquals(
            "BLEND FAILED — TRY AGAIN",
            message(failing.createBlend(encodeTasteDna(theirs))),
        )
    }

    @Test
    @DisplayName("F22 · export is aggregates only — no raw events, URLs, or device ids")
    fun exportPrivacyAndShape() {
        val p = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        p.corrections.mutedArtists.add("pritam")
        p.corrections.boosts["arijit singh"] = 2.0
        val json = exportTasteJson(p, listOf(listen("a"), listen("b")), listOf(session()), NOW)

        val root = Json.parseToJsonElement(json) as JsonObject
        assertEquals(setOf("profile", "listens", "sessions", "exportedAt"), root.keys)
        assertEquals(2, (root["listens"] as JsonArray).size)
        assertEquals(1, (root["sessions"] as JsonArray).size)
        assertTrue((root["exportedAt"] as kotlinx.serialization.json.JsonPrimitive).content.endsWith("Z"))
        val profileJson = root["profile"] as JsonObject
        val artistsJson = profileJson["artists"] as JsonObject
        assertTrue(artistsJson.containsKey("arijit singh"), "exported profile keeps real artist aggregates")
        val correctionsJson = profileJson["corrections"] as JsonObject
        assertEquals(
            "pritam",
            (correctionsJson["mutedArtists"] as JsonArray)[0].toString().trim('"'),
            "mute correction survives export",
        )

        for (leak in listOf("rawEvents", "deviceId", "url", "streamUrl", "localUri", "encrypted_media_url", "installation")) {
            assertFalse(json.contains(leak, ignoreCase = true), "no $leak in export")
        }
    }

    @Test
    @DisplayName("F22 · export JSON carries the full profile and ledger within the 180-day window")
    fun exportFullShapeAndWindow() {
        val day = 86_400_000L
        val p = profileWith("arijit singh" to 4.2)
        p.languages["hindi"] = AffinityEntry(2.0, NOW, 5)
        p.eras["1990s"] = AffinityEntry(1.5, NOW, 3)
        p.proxy.tempoDist.slow = 0.2
        p.proxy.tempoDist.mid = 0.3
        p.proxy.tempoDist.fast = 0.5
        p.daypart["evening|weekday"] = BlockCell(
            mutableMapOf("arijit singh" to 3.0),
            mutableMapOf("bollywood" to 2.0),
            0.6,
            0.1,
            0.55,
            0.12,
            4,
        )
        p.activities["workout"] = mapOf<String, Any?>("confidence" to 0.8, "lastObservedTs" to NOW - 1000L)
        p.skipProfiles["a"] = SkipProfileEntry(MutableList(10) { it }, 4)
        p.coplayTracks["a"] = mutableMapOf("b" to 0.75)
        p.coplayArtists["arijit singh"] = mutableMapOf("pritam" to 0.5)
        p.flowTracks["a"] = mutableMapOf("b" to 0.4)
        p.clusters = Clusters(
            mutableListOf(ArtistCluster("c1", "Arijit Singh", listOf("arijit singh"))),
            mutableListOf(MoodCell("m1", "Romantic", 0.5, 0.7, listOf("a"))),
        )
        p.exploration.lastScheduleTs = NOW - 5000L
        p.exploration.crossLanguageStreak = 2
        p.corrections.mutedTracks.add("muted-track")
        p.corrections.wrongLabels.add("FLOW")
        p.boundaries.weekday[BlockName.EVENING] = -15
        p.boundaries.weekend[BlockName.NIGHT] = 10

        val oldListen = listen("old").copy(startedTs = NOW - 181 * day)
        val boundaryListen = listen("boundary").copy(
            startedTs = NOW - 180 * day,
            artistId = "artist-1",
            language = "hindi",
            genre = "bollywood",
            skipBucket = 7,
            reasonCode = ReasonCode.FLOW_NEXT,
        )
        val freshListen = listen("fresh").copy(
            grade = ListenGrade.REPLAY,
            surface = SourceSurface.DAILY_MIX,
        )
        val oldSession = session().copy(id = "s-old", startTs = NOW - 181 * day, endTs = NOW - 180 * day)
        val boundarySession = session().copy(
            id = "s-boundary",
            startTs = NOW - 180 * day,
            endTs = NOW - 180 * day + 1000,
        )
        val json = exportTasteJson(
            p,
            listOf(oldListen, boundaryListen, freshListen),
            listOf(oldSession, boundarySession),
            NOW,
        )
        val root = Json.parseToJsonElement(json).obj()
        assertEquals(setOf("profile", "listens", "sessions", "exportedAt"), root.keys)

        val profileJson = root["profile"]!!.obj()
        assertEquals(
            setOf(
                "builtAt", "sessionCount", "artists", "genres", "languages", "eras", "proxy",
                "daypart", "activities", "skipProfiles", "coplayTracks", "coplayArtists",
                "flowTracks", "clusters", "exploration", "corrections", "boundaries",
            ),
            profileJson.keys,
        )
        assertEquals(
            0.5,
            (profileJson["proxy"]!!.obj()["tempoDist"]!!.obj()["fast"]!!.num()),
            1e-9,
        )
        val daypart = profileJson["daypart"]!!.obj()["evening|weekday"]!!.obj()
        assertEquals(4, daypart["sessionCount"]!!.intVal())
        assertEquals(0.6, daypart["energyMean"]!!.num(), 1e-9)
        assertEquals(
            0.8,
            profileJson["activities"]!!.obj()["workout"]!!.obj()["confidence"]!!.num(),
            1e-9,
        )
        assertEquals(4, profileJson["skipProfiles"]!!.obj()["a"]!!.obj()["listens"]!!.intVal())
        assertEquals(0.75, profileJson["coplayTracks"]!!.obj()["a"]!!.obj()["b"]!!.num(), 1e-9)
        assertEquals(0.5, profileJson["coplayArtists"]!!.obj()["arijit singh"]!!.obj()["pritam"]!!.num(), 1e-9)
        assertEquals(0.4, profileJson["flowTracks"]!!.obj()["a"]!!.obj()["b"]!!.num(), 1e-9)
        val clusters = profileJson["clusters"]!!.obj()
        assertEquals("c1", clusters["artistClusters"]!!.arr()[0].obj()["id"]!!.text())
        assertEquals("m1", clusters["moodCells"]!!.arr()[0].obj()["id"]!!.text())
        val exploration = profileJson["exploration"]!!.obj()
        assertEquals(NOW - 5000L, exploration["lastScheduleTs"]!!.longVal())
        assertEquals(2, exploration["crossLanguageStreak"]!!.intVal())
        val corrections = profileJson["corrections"]!!.obj()
        assertEquals("FLOW", corrections["wrongLabels"]!!.arr()[0].text())
        assertEquals("muted-track", corrections["mutedTracks"]!!.arr()[0].text())
        val boundaries = profileJson["boundaries"]!!.obj()
        assertEquals(-15, boundaries["weekday"]!!.obj()["evening"]!!.intVal())
        assertEquals(10, boundaries["weekend"]!!.obj()["night"]!!.intVal())

        val exportedListens = root["listens"]!!.arr()
        assertEquals(listOf("boundary", "fresh"), exportedListens.map { it.obj()["trackId"]!!.text() })
        val firstListen = exportedListens[0].obj()
        assertEquals("artist-1", firstListen["artistId"]!!.text())
        assertEquals("hindi", firstListen["language"]!!.text())
        assertEquals("bollywood", firstListen["genre"]!!.text())
        assertEquals(7, firstListen["skipBucket"]!!.intVal())
        assertEquals("FLOW_NEXT", firstListen["reasonCode"]!!.text())
        assertEquals(NOW - 180 * day, firstListen["startedTs"]!!.longVal())
        val secondListen = exportedListens[1].obj()
        assertEquals("REPLAY", secondListen["grade"]!!.text())
        assertEquals("daily_mix", secondListen["surface"]!!.text())

        val exportedSessions = root["sessions"]!!.arr()
        assertEquals(1, exportedSessions.size)
        assertEquals("s-boundary", exportedSessions[0].obj()["id"]!!.text())

        // JS JSON.stringify maps non-finite numbers to null, never invalid JSON.
        val nanProfile = profileWith("nan artist" to Double.NaN)
        nanProfile.proxy.energyPref.mean = Double.NaN
        val nanJson = exportTasteJson(
            nanProfile,
            listOf(listen("nan").copy(energy = Double.NaN)),
            emptyList(),
            NOW,
        )
        val nanRoot = Json.parseToJsonElement(nanJson).obj()
        assertEquals(
            JsonNull,
            nanRoot["profile"]!!.obj()["artists"]!!.obj()["nan artist"]!!.obj()["w"],
        )
        assertEquals(JsonNull, nanRoot["listens"]!!.arr()[0].obj()["energy"])
    }

    @Test
    @DisplayName("F22 · boost/mute/reset/toggles act on real mindbeat contracts")
    fun controlsUseRealContracts() {
        val p = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val c = controller(p)
        val before = artistAffinity(p, "arijit singh", NOW)
        assertEquals("Arijit Singh boosted", message(c.boostArtist("arijit singh")))
        assertEquals(2.0, p.corrections.boosts["arijit singh"])
        assertEquals(before * 2.0, artistAffinity(p, "arijit singh", NOW), 1e-9)

        assertEquals("Pritam muted", message(c.setMuted("Pritam", true)))
        assertTrue(c.isMuted("Pritam"))
        assertTrue("Pritam" !in p.corrections.mutedArtists, "mute key is persisted normalized lowercase")
        assertTrue("pritam" in p.corrections.mutedArtists)
        assertFalse("pritam" in topArtistsForUiNames(c), "muting removes the artist from ranked UI")
        assertEquals("Pritam un-muted", message(c.setMuted("Pritam", false)))
        assertFalse(c.isMuted("Pritam"))

        // TS `muteArtist`/`unmuteArtist` trim + lowercase keys; mixed-case/whitespace input still matches.
        assertEquals("Pritam muted", message(c.setMuted("  Pritam  ", true)))
        assertTrue(c.isMuted(" PRITAM "))
        assertEquals(1, p.corrections.mutedArtists.count { it == "pritam" })
        assertFalse("pritam" in topArtistsForUiNames(c), "trimmed lowercase mute applies to the profile artist")
        assertEquals("Pritam un-muted", message(c.setMuted(" pritam ", false)))
        assertFalse(c.isMuted("Pritam"))
        assertTrue("pritam" in topArtistsForUiNames(c))

        assertEquals("Recommendations off — your music only", message(c.toggleRecommendations()))
        assertTrue(c.recommendationsOff)
        assertEquals("Recommendations back on", message(c.toggleRecommendations()))
        assertEquals("Data saver on — about a third of the data per song", message(c.toggleDataSaver()))
        assertEquals("Full quality restored — 320 kbps", message(c.toggleDataSaver()))

        assertEquals("Taste model reset — starting fresh", message(c.reset()))
        assertTrue(c.profile.artists.isEmpty())
        assertEquals(0, c.profile.sessionCount)
    }

    @Test
    @DisplayName("F22 · suspend blend seam shares validation, honest outcomes and propagates cancellation")
    fun suspendBlendSeam() = runBlocking {
        val mine = profileWith("arijit singh" to 4.2, "pritam" to 2.0, "dua lipa" to 1.1)
        val theirs = TasteDna(
            v = 1,
            artists = listOf(DnaArtist("Arijit Singh", 3.8), DnaArtist("Coldplay", 1.0), DnaArtist("Pritam", 2.2)),
            genres = listOf(DnaArtist("bollywood", 3.0)),
            energy = 0.4,
            valence = 0.6,
            at = NOW,
        )
        val code = encodeTasteDna(theirs)

        var seen: List<String>? = null
        val ok = TasteController(mine, NOW).createBlend(code) { names ->
            seen = names
            BlendOutcome(added = 4, partial = true)
        }
        assertEquals(listOf("arijit singh", "pritam", "dua lipa", "Coldplay"), seen)
        assertEquals("BLEND CREATED · 4 SONGS · 2 SHARED · PARTIAL (TIME)", message(ok))
        assertTrue(ok.isBlendCreated())

        var resolverCalls = 0
        assertEquals(TasteEffect.None, TasteController(mine, NOW).createBlend("  ") {
            resolverCalls += 1
            BlendOutcome(1)
        })
        assertEquals(0, resolverCalls, "blank code never touches the catalog")

        val bad = TasteController(mine, NOW).createBlend("%%%garbage%%%") {
            resolverCalls += 1
            BlendOutcome(1)
        }
        assertEquals("COULDN'T READ THAT CODE — ASK FOR A FRESH ONE", message(bad))
        assertEquals(0, resolverCalls)

        val young = TasteController(profileWith("a" to 1.0, "b" to 2.0), NOW).createBlend(code) {
            resolverCalls += 1
            BlendOutcome(1)
        }
        assertEquals("YOUR DNA IS TOO YOUNG TO BLEND — LISTEN A LITTLE FIRST", message(young))
        assertEquals(0, resolverCalls)

        val saveFailed = TasteController(mine, NOW).createBlend(code) { null }
        assertEquals("COULD NOT SAVE THE BLEND — TRY AGAIN", message(saveFailed))
        assertFalse(saveFailed.isBlendCreated())

        val zero = TasteController(mine, NOW).createBlend(code) { BlendOutcome(0) }
        assertEquals("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY", message(zero))
        assertFalse(zero.isBlendCreated())

        val thrown = TasteController(mine, NOW).createBlend(code) { throw IllegalStateException("catalog exploded") }
        assertEquals("BLEND FAILED — TRY AGAIN", message(thrown))
        assertFalse(thrown.isBlendCreated())

        var cancelled = false
        try {
            TasteController(mine, NOW).createBlend(code) { throw CancellationException("cancelled") }
        } catch (e: CancellationException) {
            cancelled = e.message == "cancelled"
        }
        assertTrue(cancelled, "cancellation is always rethrown from the suspend seam")
    }

    @Test
    @DisplayName("F22 · taste action seam swallows failure honestly and rethrows cancellation")
    fun actionSeamFailureHandling() = runBlocking {
        var ran = false
        assertTrue(tasteActionSafely { ran = true }, "a completed action reports success")
        assertTrue(ran)
        assertFalse(
            tasteActionSafely { throw IllegalStateException("write failed") },
            "a thrown action reports failure instead of crashing the surface",
        )
        var rethrown = false
        try {
            tasteActionSafely { throw CancellationException("cancelled") }
        } catch (e: CancellationException) {
            rethrown = e.message == "cancelled"
        }
        assertTrue(rethrown, "cancellation must never be disguised as an honest failure")
    }

    @Test
    @DisplayName("F22 · exactly seven closed reason lines, no social proof")
    fun reasonVocabulary() {
        val lines = reasonLinesForTaste()
        assertEquals(7, lines.size)
        assertEquals(TASTE_REASON_CODES.map { reasonLine(it, "an artist") }, lines)
        assertTrue(lines.none { it.contains("fans", ignoreCase = true) })
        assertTrue(lines.all { it.isNotBlank() })
    }

    private fun topArtistsForUiNames(c: TasteController): List<String> =
        c.topArtistsForUi().map { it.first.lowercase() }
}
