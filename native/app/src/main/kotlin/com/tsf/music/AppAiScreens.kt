package com.tsf.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.buildMoodJourney
import com.tsf.music.core.mindbeat.generatePlaylistV2
import com.tsf.music.core.mindbeat.resumeSession
import com.tsf.music.core.mindbeat.topArtists
import com.tsf.music.core.model.Track
import com.tsf.music.feature.ai.ArtistPlay
import com.tsf.music.feature.ai.GenreExplorerScreen
import com.tsf.music.feature.ai.GenrePlaySource
import com.tsf.music.feature.ai.TasteActions
import com.tsf.music.feature.ai.TasteController
import com.tsf.music.feature.ai.TasteScreen
import com.tsf.music.feature.ai.WireResult
import com.tsf.music.feature.ai.WireScreen
import com.tsf.music.feature.ai.WireSound
import com.tsf.music.feature.ai.genreMapLayout
import com.tsf.music.feature.ai.playGenreSelection
import com.tsf.music.feature.ai.rewindView
import com.tsf.music.feature.ai.statsAudit
import com.tsf.music.feature.ai.computeRadarAxes
import com.tsf.music.feature.ai.radarShareText
import com.tsf.music.feature.ai.stageForPhase
import com.tsf.music.feature.ai.WirePhase
import com.tsf.music.feature.core.components.ToastController
import kotlinx.coroutines.launch

/**
 * The real `:feature:ai` screen orchestrations over the live MINDBEAT
 * runtime (issue #9 — L5c surfaces gain their production callers): Wire
 * runs the real on-device playlist generator with stage callbacks, Stats
 * audits the real ledger, Taste drives the live profile with real trust
 * controls, and GenreExplorer maps the profile's live genre vocabulary.
 */

@Composable
fun TsfWireScreen(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    onOpenStats: () -> Unit,
    onOpenPlayer: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var prompt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf<WireResult?>(null) }
    var sound by remember { mutableStateOf<WireSound?>(null) }

    // "Your Sound" audit box from the real 30-day ledger window.
    LaunchedEffect(Unit) {
        val now = runtime.now()
        val listens = runtime.ledger.getListens(30)
        val sessions = runtime.ledger.getSessions(30)
        val audit = statsAudit(listens, sessions, now)
        val top = topArtists(runtime.profile.value, now, 1).firstOrNull()
        sound = WireSound(
            streams = audit.streams,
            minutes = audit.minutes,
            streakDays = audit.streakDays,
            skipRate = audit.skipRate,
            topArtist = top?.artist,
            topArtistPlays = (top?.w?.times(100))?.toInt() ?: 0,
        )
    }

    fun runWire(text: String, variant: Int = 0) {
        if (text.isBlank() || busy) return
        busy = true
        stage = 0
        result = null
        scope.launch {
            try {
                val generated = generatePlaylistV2(
                    catalog = runtime.catalog,
                    prompt = text,
                    onStage = { s ->
                        stage = stageForPhase(
                            WirePhase.entries.firstOrNull { it.name.equals(s.phase, ignoreCase = true) }
                                ?: WirePhase.UNDERSTANDING,
                        )
                    },
                    variant = variant,
                )
                result = WireResult(
                    name = generated.name,
                    description = generated.description,
                    trackCount = generated.tracks.size,
                    artworkSeed = generated.name,
                    tracks = generated.tracks,
                )
            } finally {
                busy = false
            }
        }
    }

    if (sound == null) {
        // F29: the lazy wire sits behind the real skeleton until the first
        // sound audit returns.
        com.tsf.music.feature.core.components.PulseScreenSkeleton()
        return
    }

    WireScreen(
        prompt = prompt,
        onPromptChange = { prompt = it },
        busy = busy,
        stage = stage,
        result = result,
        sound = sound,
        onRun = { runWire(it) },
        onShuffle = {
            // Deterministic idea pick (same prompt state ⇒ same pick, G2).
            val idea = com.tsf.music.feature.ai.WIRE_IDEAS[
                (prompt.hashCode().mod(com.tsf.music.feature.ai.WIRE_IDEAS.size))
            ]
            prompt = idea
        },
        onSave = {
            val current = result ?: return@WireScreen
            scope.launch {
                val playlist = runtime.store.createPlaylist(current.name, current.tracks)
                if (playlist != null) toast.show("SAVED ${current.tracks.size} SONGS") else toast.show("SAVE FAILED")
            }
        },
        onPlay = {
            val current = result ?: return@WireScreen
            if (current.tracks.isNotEmpty()) onPlay(current.tracks, 0)
        },
        onOpenStats = onOpenStats,
        onOpenPlayer = onOpenPlayer,
        onToast = { toast.show(it) },
        now = { runtime.now() },
        playQueue = { tracks, index ->
            onPlay(tracks, index)
            tracks.size
        },
        isBrainDisabled = { runtime.brainDisabled },
        onMoodJourney = { from: MoodPoint, to: MoodPoint ->
            if (runtime.brainDisabled) {
                com.tsf.music.core.mindbeat.MoodJourneyResult(emptyList(), emptyList(), emptyList())
            } else {
                buildMoodJourney(runtime.surfaceCtx(), from, to)
            }
        },
        concertDelay = { millis -> kotlinx.coroutines.delay(millis) },
        onRunVariant = { text, variant -> runWire(text, variant) },
    )
}

@Composable
fun TsfStatsScreen(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    onOpenTaste: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var audit by remember { mutableStateOf<com.tsf.music.feature.ai.StatsAudit?>(null) }
    var rewind by remember { mutableStateOf<com.tsf.music.feature.ai.RewindView?>(null) }
    var radar by remember { mutableStateOf<com.tsf.music.feature.ai.RadarAxes?>(null) }
    var topArtists by remember { mutableStateOf<List<ArtistPlay>>(emptyList()) }
    var sessions by remember {
        mutableStateOf<List<com.tsf.music.core.mindbeat.SessionSnapshot>>(emptyList())
    }
    var byHour by remember { mutableStateOf<List<Int>>(emptyList()) }

    LaunchedEffect(Unit) {
        val now = runtime.now()
        val listens = runtime.ledger.getListens(30)
        val sessionRows = runtime.ledger.getSessions(30)
        audit = statsAudit(listens, sessionRows, now)
        rewind = rewindView(available = listens.isNotEmpty(), listens = listens, now = now)
        radar = computeRadarAxes(runtime.profile.value, listens, now)
        val counts = listens.groupBy { it.artist }.mapValues { it.value.size }
        topArtists = counts.entries
            .sortedByDescending { it.value }
            .take(12)
            .map { ArtistPlay(it.key, it.value) }
        sessions = runtime.content.allSnapshots().map { row ->
            com.tsf.music.core.mindbeat.SessionSnapshot(
                id = row.id,
                vibeLabel = row.vibeLabel,
                seedTrackIds = row.seedTrackIds,
                startedAt = row.startedAt,
                endedAt = row.endedAt,
            )
        }
        byHour = List(24) { hour ->
            listens.count { listen ->
                val cal = java.util.Calendar.getInstance()
                cal.timeInMillis = listen.startedTs
                cal.get(java.util.Calendar.HOUR_OF_DAY) == hour
            }
        }
    }

    if (audit == null) {
        // F29: the lazy stats screen sits behind the real skeleton until the
        // first ledger audit lands.
        com.tsf.music.feature.core.components.PulseScreenSkeleton()
        return
    }

    com.tsf.music.feature.ai.StatsScreen(
        audit = audit,
        rewind = rewind ?: rewindView(false, emptyList(), runtime.now()),
        radar = radar,
        topArtists = topArtists,
        onOpenTaste = onOpenTaste,
        onShareRadar = { _ ->
            radar?.let { axes -> toast.show(radarShareText(axes)) }
        },
        onResumeSessionById = { id ->
            scope.launch {
                // Real session resume: the snapshot's seed tracks + fresh
                // candidates through the L5c resume surface.
                val snapshot = runtime.content.allSnapshots().firstOrNull { it.id == id } ?: return@launch
                val known = runtime.store.getRecents() + runtime.store.getFavorites()
                val seeds = snapshot.seedTrackIds.mapNotNull { seedId -> known.firstOrNull { it.id == seedId } }
                val fresh = bestEffortSuspend("stats.resume.trending", emptyList<Track>()) {
                    runtime.catalog.trending(20)
                }
                val resumed = resumeSession(runtime.surfaceCtx(), seeds, fresh)
                if (resumed != null && resumed.isNotEmpty()) {
                    onPlay(resumed, 0)
                    toast.show("${resumed.size} RESOLVED")
                } else {
                    toast.show("SESSION UNAVAILABLE")
                }
            }
        },
        onDecadeRadio = {
            scope.launch {
                val year = 1990 + (runtime.now() / 1000).mod(35)
                val decaded = com.tsf.music.core.mindbeat.buildDecadeRadio(runtime.surfaceCtx(), year)
                if (decaded.tracks.isNotEmpty()) onPlay(decaded.tracks, 0)
                else toast.show("DECADE RADIO UNAVAILABLE")
            }
        },
        byHour = byHour,
        sessions = sessions,
        onPlayTopTracks = { tracks, index -> onPlay(tracks, index) },
    )
}

@Composable
fun TsfTasteScreen(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val profile by runtime.profile.collectAsState()

    val actions = remember(profile) {
        TasteActions(
            onBack = onBack,
            onShareDna = {
                val controller = TasteController(initialProfile = profile, now = runtime.now())
                val code = controller.dnaCode()
                if (code != null) toast.show(code) else toast.show("YOUR DNA IS TOO YOUNG TO SHARE")
            },
            onCreateBlend = { pastedCode ->
                scope.launch {
                    val controller = TasteController(
                        initialProfile = profile,
                        now = runtime.now(),
                        resolver = com.tsf.music.feature.ai.BlendResolver { artistNames ->
                            artistNames.mapNotNull { n -> runtime.profile.value.coplayArtists[n]?.size }
                                .maxOrNull()
                        },
                    )
                    when (val effect = controller.createBlend(pastedCode)) {
                        is com.tsf.music.feature.ai.TasteEffect.Toast -> toast.show(effect.message)
                        else -> {}
                    }
                }
            },
            onExport = {
                scope.launch {
                    val controller = TasteController(
                        initialProfile = profile,
                        now = runtime.now(),
                        listens = runtime.ledger.getListens(180),
                        sessions = runtime.ledger.getSessions(180),
                    )
                    when (val effect = controller.exportJson()) {
                        is com.tsf.music.feature.ai.TasteEffect.Exported -> {
                            runtime.kv.set("tsf.tasteExport.v1", effect.json)
                            toast.show("EXPORTED ${effect.json.length / 1024} KB")
                        }
                        else -> {}
                    }
                }
            },
            onToggleRecommendations = {
                scope.launch {
                    runtime.setIntelligenceEnabled(runtime.brainDisabled)
                    toast.show(if (runtime.brainDisabled) "RECOMMENDATIONS ON" else "RECOMMENDATIONS OFF")
                }
            },
            onToggleDataSaver = {
                scope.launch {
                    val next = !runtime.store.getDataSaver()
                    runtime.store.setDataSaver(next)
                    com.tsf.music.core.network.NetworkRuntime.dataSaverActive = next
                    toast.show(if (next) "DATA SAVER ON" else "DATA SAVER OFF")
                }
            },
            onBoostArtist = { name -> scope.launch { runtime.playback.boostArtist(name) } },
            onMuteArtist = { name, muted ->
                scope.launch {
                    if (muted) runtime.playback.muteArtist(name) else runtime.playback.boostArtist(name)
                }
            },
            onReset = {
                scope.launch {
                    runtime.resetProfileAndOnboarding()
                    toast.show("PROFILE RESET")
                }
            },
            onResetAsync = {
                runtime.resetProfileAndOnboarding()
                toast.show("PROFILE RESET")
            },
        )
    }

    TasteScreen(
        profile = profile,
        actions = actions,
        recommendationsOff = runtime.brainDisabled,
        dataSaver = runtime.store.getDataSaver(),
    )
}

@Composable
fun TsfGenreExplorerScreen(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val profile by runtime.profile.collectAsState()

    val bubbles = remember(profile) {
        val genres = profile.genres.keys.toList().ifEmpty {
            com.tsf.music.core.mindbeat.GENRE_PRIORS.keys.toList()
        }
        genreMapLayout(genres = genres, seed = 1994).values.toList()
    }

    val playSource = remember(runtime) {
        object : GenrePlaySource {
            override suspend fun search(query: String, limit: Int): List<Track> =
                runtime.catalog.search(query, limit)

            override suspend fun playQueue(rows: List<Track>, startIndex: Int): Int {
                if (rows.isEmpty()) return 0
                runtime.audio.controller.playQueue(rows, startIndex.coerceIn(0, rows.size - 1))
                return rows.size
            }
        }
    }

    GenreExplorerScreen(
        bubbles = bubbles,
        onGenreTap = { genre ->
            scope.launch {
                val message = playGenreSelection(genre, playSource)
                toast.show(message)
            }
        },
        onBack = onBack,
        playSource = playSource,
        onToast = { toast.show(it) },
    )
}
