package com.tsf.music.feature.ai

import com.tsf.music.core.mindbeat.Concert
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

private const val CONCERT_NOW = 1_756_400_000_000L
private const val CONCERT_START = CONCERT_NOW + 30_000L

private fun concertFixture(): List<ConcertTrackInput> = listOf(
    ConcertTrackInput(
        id = "a1",
        title = "Tum Hi Ho",
        artist = "Arijit Singh",
        streamUrl = "http://x/leak-me",
        duration = 261.2,
    ),
    ConcertTrackInput(id = "b2", title = "Apna Bana Le", artist = "Sachin-Jigar"),
    ConcertTrackInput(
        id = "c3",
        title = "कल हो ना हो",
        artist = "Sonu Nigam",
        artwork = "http://art/c3",
    ),
)

private fun forgedConcert(json: String): String = bytesToB64url(utf8Bytes(json))

class ConcertTest {

    @Test
    @DisplayName("F23 concert · encode/decode round-trip is lossless including Hindi UTF-8")
    fun roundTripLossless() {
        val code = encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW)
        assertNotNull(code)
        val payload = decodeConcert(code)
        assertNotNull(payload)
        assertEquals(1, payload!!.v)
        assertEquals(CONCERT_START, payload.startAt)
        assertEquals(CONCERT_NOW, payload.at)
        assertEquals(listOf("a1", "b2", "c3"), payload.tracks.map { it.id })
        assertEquals("Tum Hi Ho", payload.tracks[0].title)
        assertEquals("Arijit Singh", payload.tracks[0].artist)
        assertEquals("कल हो ना हो", payload.tracks[2].title)
        assertEquals("http://art/c3", payload.tracks[2].artwork)
    }

    @Test
    @DisplayName("F23 concert · duration rounds to the integer second and absent optionals stay absent")
    fun durationAndOptionals() {
        val payload = decodeConcert(encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW))!!
        assertEquals(261.0, payload.tracks[0].duration)
        assertNull(payload.tracks[1].artwork)
        assertNull(payload.tracks[1].duration)
        assertNull(payload.tracks[1].source)
        val raw = bytesToUtf8(b64urlToBytes(encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW)!!))
        val secondRow = raw.substringAfter("\"id\":\"b2\"")
        assertFalse(secondRow.substringBefore("}").contains("\"artwork\""))
        assertFalse(secondRow.substringBefore("}").contains("\"duration\""))
    }

    @Test
    @DisplayName("F23 concert · same room encodes to the SAME byte-for-byte code (deterministic)")
    fun deterministicCode() {
        val a = encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW)
        val b = encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW)
        assertEquals(a, b)
    }

    @Test
    @DisplayName("F23 concert · streamUrl is stripped at the type level and never appears in the decoded payload")
    fun stripStreamUrl() {
        assertNotNull(concertFixture()[0].streamUrl)
        val code = encodeConcert(concertFixture(), CONCERT_START, CONCERT_NOW)!!
        val payload = decodeConcert(code)!!
        for (t in payload.tracks) {
            assertFalse(t.toString().contains("leak-me"))
        }
        val raw = bytesToUtf8(b64urlToBytes(code))
        assertFalse(raw.contains("leak-me"))
        assertFalse(raw.contains("streamUrl"))
    }

    @Test
    @DisplayName("F23 concert · garbage, blank, wrong version, forged handles and unknown sources decode to null")
    fun tolerantDecode() {
        assertNull(decodeConcert(null))
        assertNull(decodeConcert(""))
        assertNull(decodeConcert("!!!not-base64url!!!"))
        assertNull(decodeConcert("aGVsbG8="))
        assertNull(decodeConcert(bytesToB64url(utf8Bytes("hello"))))

        val wrongVersion = forgedConcert("""{"v":999,"startAt":$CONCERT_START,"at":$CONCERT_NOW,"tracks":[{"id":"x","title":"t","artist":"a"}]}""")
        assertNull(decodeConcert(wrongVersion))

        for (handle in listOf("streamUrl", "previewUrl", "encryptedUrl")) {
            val poisoned = forgedConcert(
                """{"v":1,"startAt":$CONCERT_START,"at":$CONCERT_NOW,"tracks":[{"id":"x","title":"t","artist":"a","$handle":"http://x/handle"}]}""",
            )
            assertNull(decodeConcert(poisoned), "forged $handle must be rejected")
        }

        val napster = forgedConcert(
            """{"v":1,"startAt":$CONCERT_START,"at":$CONCERT_NOW,"tracks":[{"id":"x","title":"t","artist":"a","source":"napster"}]}""",
        )
        assertNull(decodeConcert(napster))
    }

    @Test
    @DisplayName("F23 concert · room size cap: 50 encodes, 51 refuses, empty refuses, unnamed rows rejected")
    fun roomSizeCap() {
        val fifty = (0 until 50).map { i ->
            ConcertTrackInput(id = "t$i", title = "s$i", artist = "a")
        }
        val encoded = encodeConcert(fifty, CONCERT_START, CONCERT_NOW)
        assertNotNull(encoded)
        assertEquals(50, decodeConcert(encoded!!)!!.tracks.size)

        val fiftyOne = fifty + ConcertTrackInput(id = "t50", title = "s50", artist = "a")
        assertNull(encodeConcert(fiftyOne, CONCERT_START, CONCERT_NOW))
        val forged51 = forgedConcert(
            """{"v":1,"startAt":$CONCERT_START,"at":$CONCERT_NOW,"tracks":[${fiftyOne.joinToString(",") { """{"id":"${it.id}","title":"${it.title}","artist":"${it.artist}"}""" }}]}""",
        )
        assertNull(decodeConcert(forged51))

        assertNull(encodeConcert(emptyList(), CONCERT_START, CONCERT_NOW))

        val mixed = (0 until 51).map { i ->
            if (i == 7) ConcertTrackInput(id = "t$i")
            else ConcertTrackInput(id = "t$i", title = "s$i", artist = "a")
        }
        assertNull(encodeConcert(mixed, CONCERT_START, CONCERT_NOW))
        // A 50-row room with one unnamed row drops the unnamed row (49

        // nameable rows still encode — exactly TS pickConcertTrack).
        val partial = encodeConcert(mixed.take(50), CONCERT_START, CONCERT_NOW)
        assertNotNull(partial)
        assertEquals(49, decodeConcert(partial!!)!!.tracks.size)
    }

    @Test
    @DisplayName("F23 concert · pickConcertTrack refuses unnamed rows and sanitises identities")
    fun pickConcertTrackRules() {
        assertNull(pickConcertTrack(null))
        assertNull(pickConcertTrack(ConcertTrackInput(id = "x")))
        assertNull(pickConcertTrack(ConcertTrackInput(id = "x", title = "t")))
        // pickConcertTrack is the stripper, not the validator: an unknown
        // provider identifier is dropped while the nameable row survives.
        assertEquals(
            ConcertTrack("x", "t", "a"),
            pickConcertTrack(ConcertTrackInput(id = "x", title = "t", artist = "a", source = "napster")),
        )
        val picked = pickConcertTrack(ConcertTrackInput(id = "x", title = "t", artist = "a", duration = 0.0))
        assertEquals(ConcertTrack("x", "t", "a"), picked)
        val saavn = pickConcertTrack(
            ConcertTrackInput(id = "x", title = "t", artist = "a", source = "saavn", saavnId = "sid"),
        )
        assertEquals("sid", saavn!!.saavnId)
    }

    @Test
    @DisplayName("F23 concert · field caps slice at encode and reject forged over-cap fields at decode")
    fun fieldCaps() {
        val huge = encodeConcert(
            listOf(ConcertTrackInput(id = "t0", title = "x".repeat(262_144), artist = "a")),
            CONCERT_START,
            CONCERT_NOW,
        )
        assertNotNull(huge)
        assertTrue(huge!!.length < 2_000)
        assertEquals(Concert.MAX_TITLE_CHARS, decodeConcert(huge)!!.tracks[0].title.length)

        val forged = forgedConcert(
            """{"v":1,"startAt":$CONCERT_START,"at":$CONCERT_NOW,"tracks":[{"id":"t0","title":"${"x".repeat(501)}","artist":"a"}]}""",
        )
        assertNull(decodeConcert(forged))
    }

    @Test
    @DisplayName("F23 concert · code size cap refuses on sight before decode and refuses oversized encode")
    fun codeSizeCap() {
        assertNull(decodeConcert("A".repeat(100_000)))
        assertNull(decodeConcert("A".repeat(70_000)))

        val fat = (0 until 50).map { i ->
            ConcertTrackInput(
                id = "t$i",
                title = "T".repeat(500),
                artist = "A".repeat(300),
                artwork = "h".repeat(1000),
            )
        }
        assertNull(encodeConcert(fat, CONCERT_START, CONCERT_NOW))

        val deadBand = (0 until 50).map { i ->
            ConcertTrackInput(
                id = "t$i",
                title = "T".repeat(500),
                artist = "A".repeat(300),
                artwork = "h".repeat(300),
            )
        }
        assertNull(encodeConcert(deadBand, CONCERT_START, CONCERT_NOW))

        val near = (0 until 50).map { i ->
            ConcertTrackInput(
                id = "t$i",
                title = "T".repeat(500),
                artist = "A".repeat(300),
                artwork = "h".repeat(60),
            )
        }
        val code = encodeConcert(near, CONCERT_START, CONCERT_NOW)
        assertNotNull(code)
        assertTrue(code!!.length <= Concert.MAX_CODE_CHARS)
        assertEquals(50, decodeConcert(code)!!.tracks.size)
    }

    @Test
    @DisplayName("F23 concert · concertStartPlan honours the exact ±500ms drift window and never returns negative wait")
    fun startPlanDrift() {
        val payload = ConcertPayload(
            v = 1,
            startAt = CONCERT_NOW + 30_000L,
            at = CONCERT_NOW,
            tracks = listOf(ConcertTrack("x", "t", "a")),
        )
        val early = concertStartPlan(payload, CONCERT_NOW)
        assertEquals(30_000L, early.delayMs)
        assertFalse(early.late)

        assertFalse(concertStartPlan(payload, CONCERT_NOW + 30_000L).late)
        assertFalse(concertStartPlan(payload, CONCERT_NOW + 30_000L + 500L).late, "exactly 500ms past is inside drift")
        val beyond = concertStartPlan(payload, CONCERT_NOW + 30_000L + 501L)
        assertTrue(beyond.late, "501ms past is honestly late")
        assertEquals(0L, beyond.delayMs)
    }

    @Test
    @DisplayName("F23 concert · concertRowToTrack builds a rescue-ready Track field-by-field with no playback handle")
    fun rowToTrack() {
        val resolved = concertRowToTrack(
            ConcertTrack(id = "saavn-abc", title = "T", artist = "A", source = "saavn", saavnId = "abc"),
        )
        assertEquals("saavn-abc", resolved.id)
        assertEquals("T", resolved.title)
        assertEquals("A", resolved.artist)
        assertEquals("", resolved.artwork)
        assertEquals(0.0, resolved.duration)
        assertEquals(TrackSource.SAAVN, resolved.source)
        assertEquals("abc", resolved.saavnId)
        assertFalse(resolved.previewOnly)
        assertNull(resolved.streamUrl)
        assertNull(resolved.encryptedUrl)
        assertNull(resolved.previewUrl)

        val legacy = concertRowToTrack(ConcertTrack(id = "x", title = "T", artist = "A"))
        assertEquals(TrackSource.SAAVN, legacy.source)
        assertNull(legacy.saavnId)

        val itunes = concertRowToTrack(ConcertTrack(id = "i", title = "T", artist = "A", source = "itunes"))
        assertEquals(TrackSource.ITUNES, itunes.source)
        val youtube = concertRowToTrack(ConcertTrack(id = "y", title = "T", artist = "A", source = "youtube"))
        assertEquals(TrackSource.YOUTUBE, youtube.source)

        val encoded = encodeConcert(
            listOf(
                ConcertTrackInput(
                    id = "saavn-abc",
                    title = "T",
                    artist = "A",
                    source = "saavn",
                    saavnId = "abc",
                    streamUrl = "http://leak",
                ),
            ),
            CONCERT_START,
            CONCERT_NOW,
        )
        val payload = decodeConcert(encoded!!)!!
        assertEquals("saavn", payload.tracks[0].source)
        assertEquals("abc", payload.tracks[0].saavnId)
        assertFalse(encoded.contains("leak"))
    }

    @Test
    @DisplayName("F23 concert · a queue Track converts to a stripped input without exposing stream fields")
    fun queueTrackConversion() {
        val track = Track(
            id = "q1",
            title = "Queue Song",
            artist = "Artist",
            artwork = "http://art",
            duration = 180.6,
            source = TrackSource.SAAVN,
            saavnId = "sid1",
            encryptedUrl = "http://enc",
            previewUrl = "http://prev",
            streamUrl = "http://stream",
        )
        val input = concertInputOf(track)
        val picked = pickConcertTrack(input)!!
        assertEquals("q1", picked.id)
        assertEquals("Queue Song", picked.title)
        assertEquals("http://art", picked.artwork)
        assertEquals(181.0, picked.duration)
        assertEquals("saavn", picked.source)
        assertEquals("sid1", picked.saavnId)
        assertFalse(picked.toString().contains("http://stream"))
    }
}
