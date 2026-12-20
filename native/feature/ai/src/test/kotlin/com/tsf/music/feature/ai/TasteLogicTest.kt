package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.BlockName
import com.tsf.music.core.mindbeat.DayKind
import com.tsf.music.core.mindbeat.ListenRecord
import com.tsf.music.core.mindbeat.SessionRecord
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.artistAffinity
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.mindbeat.reasonLine
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
        assertTrue("pritam" in topArtistsForUiNames(c), "muting removes the artist from ranked UI")
        assertEquals("Pritam un-muted", message(c.setMuted("Pritam", false)))
        assertFalse(c.isMuted("Pritam"))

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
