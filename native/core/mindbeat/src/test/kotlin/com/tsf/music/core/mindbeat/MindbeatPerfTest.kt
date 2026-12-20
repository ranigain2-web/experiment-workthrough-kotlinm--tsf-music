package com.tsf.music.core.mindbeat

import com.tsf.music.core.model.EventType
import com.tsf.music.core.model.ListenGrade
import com.tsf.music.core.model.SourceSurface
import com.tsf.music.core.model.Track
import com.tsf.music.core.model.TrackSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import kotlin.math.floor

/**
 * Wave 4 L6 lock tests — C49 JVM performance budgets (§10.3), ported from
 * `tests/ai/perf.test.ts`.
 *
 * Every budget asserts the plan number AND prints the measured value so
 * regressions are visible. Corpus mirrors the seeded 90-day ledger
 * (`tests/ai/corpus.ts: ninetyDayLedger`).
 */
class MindbeatPerfTest {
    private val now = 1_750_000_000_000L
    private val day = 86_400_000L

    private data class Corpus(
        val listens: List<ListenRecord>,
        val sessions: List<SessionRecord>,
    )

    private fun communities(): List<List<String>> = listOf(
        listOf("arijit singh", "shreya ghoshal", "pritam", "jubin nautiyal"),
        listOf("diljit dosanjh", "ap dhillon", "guru randhawa", "karan aujla"),
        listOf("eminem", "linkin park", "imagine dragons", "drake"),
        listOf("nusrat fateh ali khan", "kailash kher", "rekha bhardwaj"),
    )

    private fun listenOf(
        trackId: String,
        artist: String,
        startedTs: Long,
        sessionId: String,
        ratio: Double,
        energy: Double,
        valence: Double,
    ): ListenRecord {
        val durationMs = 210_000.0
        val grade = when {
            ratio >= 0.95 -> ListenGrade.COMPLETED
            ratio >= 0.75 -> ListenGrade.LATE_SKIP
            ratio >= 0.3 -> ListenGrade.MID_SKIP
            ratio < 5.0 / 210.0 -> ListenGrade.INSTANT_REJECT
            else -> ListenGrade.EARLY_SKIP
        }
        return ListenRecord(
            trackId = trackId,
            artist = artist,
            title = "Song $trackId",
            sessionId = sessionId,
            surface = SourceSurface.USER_QUEUE,
            startedTs = startedTs,
            listenedMs = Math.round(durationMs * ratio).toDouble(),
            durationMs = durationMs,
            completionRatio = ratio,
            grade = grade,
            skipBucket = maxOf(1, minOf(10, kotlin.math.ceil(ratio * 10.0).toInt())),
            wasRecommended = false,
            explorationSlot = false,
            energy = energy,
            valence = valence,
        )
    }

    /** ~20k raw events / ~6k graded listens over 90 days (seeded 7). */
    private fun ninetyDayLedger(): Corpus {
        val rand = seededRandom(7)
        val communities = communities()
        val listens = mutableListOf<ListenRecord>()
        val sessions = mutableListOf<SessionRecord>()
        val start = now - 90 * day
        for (s in 0 until 180) {
            val sessionId = "s90-$s"
            val startTs = start + (s * 0.5 * day).toLong() +
                floor(rand() * 4 * 3_600_000).toLong()
            sessions.add(
                SessionRecord(
                    id = sessionId,
                    startTs = startTs,
                    daypart = BlockName.EVENING,
                    dayKind = if (s % 7 == 5 || s % 7 == 6) DayKind.WEEKEND else DayKind.WEEKDAY,
                    trackCount = 34,
                    totalListenMs = 34 * 190_000.0,
                ),
            )
            val community = communities[s % 4]
            for (i in 0 until 34) {
                val artist = community[floor(rand() * community.size).toInt()]
                val ratio = if (rand() < 0.72) 1.0 else rand()
                val trackNum = floor(rand() * 10).toInt()
                val energy = 0.25 + rand() * 0.5
                val valence = 0.25 + rand() * 0.5
                val trackId = "t-${artist.replace(Regex("\\s+"), "-")}-$trackNum"
                listens.add(
                    listenOf(
                        trackId,
                        artist,
                        startTs + i * 210_000L,
                        sessionId,
                        ratio,
                        energy,
                        valence,
                    ),
                )
            }
        }
        listens.sortBy { it.startedTs }
        return Corpus(listens, sessions)
    }

    private fun syntheticEvents(): List<LedgerEvent> = (0 until 14_000).map { i ->
        LedgerEvent(
            id = "pe-$i",
            ts = now - 90 * day + i * 500_000L,
            type = EventType.TRACK_HEARTBEAT,
            sessionId = "s90-0",
            trackId = "t-$i",
            payload = mapOf("elapsedMs" to i),
        )
    }

    private val corpus: Corpus by lazy { ninetyDayLedger() }
    private val events: List<LedgerEvent> by lazy { syntheticEvents() }
    /** TS parity: profile reads/decides run on listens+sessions (no raw events). */
    private val baseProfile: TasteProfile by lazy {
        buildProfile(corpus.listens, emptyList(), corpus.sessions, BuildOptions(now = now))
    }

    private fun msOf(startNanos: Long): Double = (System.nanoTime() - startNanos) / 1_000_000.0

    private fun p50(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    private fun p95(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[minOf(sorted.size - 1, floor(sorted.size * 0.95).toInt())]
    }

    private fun perfFeatures(energy: Double): TrackFeatures = TrackFeatures(
        energy = energy,
        valence = 0.5,
        tempoClass = TempoClass.MID,
        confidence = 0.6,
        source = FeatureSource.PRIOR,
    )

    private fun perfCandidates(n: Int): List<Candidate> {
        val artists = listOf("arijit singh", "shreya ghoshal", "diljit dosanjh", "eminem", "new artist")
        val pools = listOf(
            CandidatePool.AFFINITY,
            CandidatePool.NEIGHBORHOOD,
            CandidatePool.DAYPART,
            CandidatePool.CULTURAL,
            CandidatePool.DISCOVERY,
        )
        return (0 until n).map { i ->
            Candidate(
                trackId = "perf-$i",
                artist = artists[i % artists.size],
                language = "hindi",
                features = perfFeatures((i % 10) / 10.0),
                pool = pools[i % pools.size],
            )
        }
    }

    // ── C49: mindbeat budgets ───────────────────────────────────────────

    @Test
    @DisplayName("C49: profile rebuild of a 90-day ~20k-event ledger stays under 3000 ms")
    fun c49ProfileRebuildBudget() {
        assertTrue(corpus.listens.size > 5000)
        val t0 = System.nanoTime()
        val profile = buildProfile(corpus.listens, events, corpus.sessions, BuildOptions(now = now))
        val dt = msOf(t0)
        println("[perf] profile rebuild: ${"%.0f".format(dt)} ms for ${corpus.listens.size} listens + ${events.size} events")
        assertEquals(180, profile.sessionCount)
        assertTrue(dt < PerfBudgets.PROFILE_REBUILD_MS, "profile rebuild took $dt ms")
        // Margin check: a mid-range phone is ~3-5x slower than this box.
        assertTrue(dt < 1000.0, "profile rebuild lost its 3x headroom: $dt ms")
    }

    @Test
    @DisplayName("C49: decision engine p95 stays under 150 ms across 40 queries of 500 candidates")
    fun c49DecisionEngineBudget() {
        val profile = baseProfile
        val brain = SessionBrain(now)
        for (l in corpus.listens.takeLast(12)) brain.push(l)

        val arms = LinkedHashMap<String, Arm>()
        val artistNames = listOf("arijit singh", "shreya ghoshal", "diljit dosanjh", "eminem", "new artist")
        for (a in artistNames) arms["a:$a"] = Arm(alpha = 3.0, beta = 2.0)

        val flow = LinkedHashMap<String, MutableMap<String, Double>>()
        flow["perf-0"] = LinkedHashMap<String, Double>().apply {
            for (c in perfCandidates(8)) put(c.trackId, 0.5)
        }
        val flowProfile = profile.copy(flowTracks = flow)
        val deps = EngineDeps(profile = flowProfile, session = brain.state, now = now, banditArms = arms)
        val ctx = DecisionContext(
            surface = SourceSurface.SMART_SHUFFLE,
            block = BlockName.EVENING,
            dayKind = DayKind.WEEKDAY,
            seedTrackIds = listOf("x"),
            seedArtists = listOf("arijit singh"),
            requested = 12,
        )
        val candidates = perfCandidates(500)

        val durations = ArrayList<Double>()
        for (q in 0 until 40) {
            val t0 = System.nanoTime()
            decide(candidates, ctx, deps)
            durations.add(msOf(t0))
        }
        val median = p50(durations)
        val p95 = p95(durations)
        println("[perf] decide(): median ${"%.1f".format(median)} ms, p95 ${"%.1f".format(p95)} ms (500 candidates → 12 picks)")
        assertTrue(p95 < PerfBudgets.DECISION_QUERY_MS, "decide p95 took $p95 ms")
        assertTrue(median < 50.0, "decide median took $median ms")
    }

    @Test
    @DisplayName("C49: profile top-10 read + decay stays under 50 ms")
    fun c49ProfileReadBudget() {
        val profile = baseProfile
        val t0 = System.nanoTime()
        val top = topArtists(profile, now, 10)
        val dt = msOf(t0)
        println("[perf] topArtists read: ${"%.2f".format(dt)} ms → ${top.size} artists")
        assertEquals(10, top.size)
        assertTrue(dt < PerfBudgets.PROFILE_READ_MS, "profile read took $dt ms")
    }

    @Test
    @DisplayName("C49: co-play neighbor lookup stays under 20 ms")
    fun c49CoplayLookupBudget() {
        val profile = baseProfile
        val keys = profile.coplayArtists.keys.toList()
        assertTrue(keys.isNotEmpty())
        val t0 = System.nanoTime()
        var hits = 0
        for (k in keys) {
            val top5 = profile.coplayArtists.getValue(k).entries
                .sortedByDescending { it.value }
                .take(5)
            if (top5.isNotEmpty()) hits += 1
        }
        val dt = msOf(t0)
        println("[perf] coplay lookups: ${"%.2f".format(dt)} ms for ${keys.size} artists ($hits with neighbors)")
        assertTrue(hits > 0)
        assertTrue(dt < PerfBudgets.COPLAY_LOOKUP_MS, "coplay lookup took $dt ms")
    }

    @Test
    @DisplayName("C49: ledger heartbeat writes amortize under 10 ms over 300 heartbeats")
    fun c49LedgerWriteBudget() = runBlocking {
        val store = MemoryLedgerStore()
        var clock = now
        val ledger = EventLedger(store, { clock })
        ledger.init()
        ledger.onAppActive()
        ledger.trackStarted(
            TrackStartMeta(
                trackId = "t-perf",
                artist = "arijit singh",
                title = "Perf Track",
                durationMs = 3_600_000.0,
                energy = 0.5,
                valence = 0.5,
                wasRecommended = false,
            ),
            SourceSurface.USER_QUEUE,
        )
        val before = store.countEvents()
        val n = 300
        val t0 = System.nanoTime()
        for (i in 0 until n) {
            clock += 1000
            ledger.heartbeat((i + 1) * 10_000.0)
        }
        val dt = msOf(t0) / n
        val emitted = store.countEvents() - before
        println("[perf] ledger write: ${"%.3f".format(dt)} ms amortized over $n heartbeats ($emitted emitted)")
        assertEquals(n, emitted)
        assertTrue(dt < PerfBudgets.LEDGER_WRITE_AMORTIZED_MS, "ledger write amortized $dt ms")
    }

    @Test
    @DisplayName("C49: cold-start snapshot restore + deferred rebuild slice stays under 80 ms")
    fun c49ColdStartBudget() = runBlocking {
        val backing = MemoryLedgerStore()
        val slowStore = object : LedgerStore by backing {
            override suspend fun getListens(sinceTs: Long?): List<ListenRecord> {
                delay(150) // a slow ledger scan must never block the boot slice
                return backing.getListens(sinceTs)
            }
        }
        val snapshot = baseProfile.copy(builtAt = now - 10_000L)
        saveProfileSnapshot(slowStore, snapshot)
        slowStore.setKV(TrustKeys.INTELLIGENCE_DISABLED, false)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val rebuilt = CompletableDeferred<TasteProfile>()
        try {
            val t0 = System.nanoTime()
            val killSwitch = MindbeatKillSwitch(slowStore)
            assertFalse(killSwitch.hydrate())
            val instant = loadProfileSnapshot(slowStore, now)
            val brain = SessionBrain(now)
            val job = deferProfileRebuild(slowStore, scope, now) { rebuilt.complete(it) }
            val dt = msOf(t0)
            println("[perf] cold-start slice: ${"%.2f".format(dt)} ms (snapshot restored, rebuild deferred)")
            assertTrue(dt < PerfBudgets.COLD_START_DELTA_MS, "cold-start slice took $dt ms")
            assertEquals(snapshot, instant)
            assertEquals(now, brain.state.startTs)

            val updated = withTimeout(5000) { rebuilt.await() }
            job.join()
            assertEquals(now, updated.builtAt)
            assertEquals(updated, loadProfileSnapshot(slowStore, now))

            // No snapshot ⇒ honest empty profile at `now`.
            val empty = loadProfileSnapshot(MemoryLedgerStore(), now)
            assertEquals(now, empty.builtAt)
            assertEquals(0, empty.sessionCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    @DisplayName("C49: AI playlist end-to-end p95 stays under 10 s across the prompt corpus")
    fun c49AiPlaylistEndToEndBudget() = runBlocking {
        val catalog = object : CatalogApi {
            override suspend fun search(query: String, limit: Int): List<Track> =
                perfCandidates(limit).mapIndexed { i, c ->
                    Track(
                        id = "e2e-$i",
                        title = "Track $i",
                        artist = c.artist,
                        artwork = "",
                        duration = 210.0,
                        source = TrackSource.SAAVN,
                        previewOnly = false,
                    )
                }

            override suspend fun artistTracks(artist: String, limit: Int): List<Track> = emptyList()
            override suspend fun trending(limit: Int): List<Track> = emptyList()
        }
        val prompts = listOf(
            "sad but hopeful 90s Hindi for a long drive, no remixes",
            "Punjabi gym bangers",
            "chill gaane for late night drive",
            "Arijit Singh heartbreak hits",
            "90s Bollywood romantic classics",
            "Eminem angry motivation",
            "wedding dance party hindi",
            "A R Rahman soulful classics",
        )
        assertTrue(prompts.size >= 6)
        val durations = ArrayList<Double>()
        for (prompt in prompts) {
            val t0 = System.nanoTime()
            val result = generatePlaylistV2(catalog, prompt)
            durations.add(msOf(t0))
            assertTrue(result.tracks.isNotEmpty(), "empty playlist for '$prompt'")
        }
        val p95 = p95(durations)
        println("[perf] ai playlist e2e: p95 ${"%.0f".format(p95)} ms over ${prompts.size} prompts")
        assertTrue(p95 < PerfBudgets.AI_PLAYLIST_END_TO_END_MS, "AI playlist p95 took $p95 ms")
    }
}
