package com.tsf.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.tsf.music.core.mindbeat.Corrections
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.History
import com.tsf.music.core.mindbeat.MoodPoint
import com.tsf.music.core.mindbeat.TasteDna as TasteDnaConfig
import com.tsf.music.core.mindbeat.TasteProfile
import com.tsf.music.core.mindbeat.buildDecadeRadio
import com.tsf.music.core.mindbeat.buildMoodJourney
import com.tsf.music.core.mindbeat.generatePlaylistV2
import com.tsf.music.core.mindbeat.pickThisDay
import com.tsf.music.core.mindbeat.resumeSession
import com.tsf.music.core.mindbeat.topArtists
import com.tsf.music.core.model.SafetyFilter
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.lookupArtistPhoto
import com.tsf.music.core.network.reconcileRecordings
import com.tsf.music.core.network.recordingKey
import com.tsf.music.feature.ai.ArtistPlay
import com.tsf.music.feature.ai.BlendOutcome
import com.tsf.music.feature.ai.GenreExplorerScreen
import com.tsf.music.feature.ai.GenrePlaySource
import com.tsf.music.feature.ai.StatsTopTrack
import com.tsf.music.feature.ai.TasteActions
import com.tsf.music.feature.ai.TasteController
import com.tsf.music.feature.ai.TasteEffect
import com.tsf.music.feature.ai.TasteScreen
import com.tsf.music.feature.ai.WirePhase
import com.tsf.music.feature.ai.WireResult
import com.tsf.music.feature.ai.WireScreen
import com.tsf.music.feature.ai.WireSound
import com.tsf.music.feature.ai.computeRadarAxes
import com.tsf.music.feature.ai.dialDecadeRadio
import com.tsf.music.feature.ai.genreMapLayout
import com.tsf.music.feature.ai.isBlendCreated
import com.tsf.music.feature.ai.playGenreSelection
import com.tsf.music.feature.ai.radarShareText
import com.tsf.music.feature.ai.rewindView
import com.tsf.music.feature.ai.stageForPhase
import com.tsf.music.feature.ai.statsAudit
import com.tsf.music.feature.ai.statsTimeMachineYear
import com.tsf.music.feature.ai.statsTopTracks
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.share.PulseShareHost
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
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
    playQueue: suspend (List<Track>, Int) -> Int = { tracks, index ->
        if (tracks.isEmpty()) 0
        else runtime.audio.controller.playQueue(
            tracks,
            index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
        )
    },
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
        playQueue = playQueue,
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
    onBack: () -> Unit = {},
    shareHost: PulseShareHost? = null,
    playQueue: suspend (List<Track>, Int) -> Int = { tracks, index ->
        if (tracks.isEmpty()) 0
        else runtime.audio.controller.playQueue(
            tracks,
            index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
        )
    },
) {
    val scope = rememberCoroutineScope()
    val host = remember(runtime, shareHost) {
        shareHost ?: AndroidPulseShareHost(
            context = runtime.appContext,
            statusSink = { message -> toast.show(message) },
        )
    }
    var audit by remember { mutableStateOf<com.tsf.music.feature.ai.StatsAudit?>(null) }
    var rewind by remember { mutableStateOf<com.tsf.music.feature.ai.RewindView?>(null) }
    var radar by remember { mutableStateOf<com.tsf.music.feature.ai.RadarAxes?>(null) }
    var topArtists by remember { mutableStateOf<List<ArtistPlay>>(emptyList()) }
    var topTracks by remember { mutableStateOf<List<StatsTopTrack>>(emptyList()) }
    var sessions by remember {
        mutableStateOf<List<com.tsf.music.core.mindbeat.SessionSnapshot>>(emptyList())
    }
    var byHour by remember { mutableStateOf<List<Int>>(emptyList()) }
    var timeMachine by remember { mutableStateOf<HistoricalDay?>(null) }
    var timeMachineLoading by remember { mutableStateOf(true) }
    var decadeBusy by remember { mutableStateOf(false) }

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
        val ledgerTop = statsTopTracks(runtime.ledger.getListens(180), 10)
        topTracks = if (ledgerTop.isNotEmpty()) {
            ledgerTop
        } else {
            runtime.store.getStats().topTracks.map { StatsTopTrack(it.track, it.count) }
        }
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
        val since = now - History.LOOKBACK_YEARS.toLong() *
            History.DAYS_PER_LOOKBACK_YEAR.toLong() * 86_400_000L
        timeMachine = bestEffortSuspend("stats.history", null as HistoricalDay?) {
            pickThisDay(runtime.ledgerStore.getHistoricalDays(since), now)
        }
        timeMachineLoading = false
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
        onBack = onBack,
        onShareRadar = { text ->
            scope.launch { shareTextViaHost(host, text, toast) }
        },
        onShareRadarAsync = { text -> shareTextViaHost(host, text, toast) },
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
            if (!decadeBusy) {
                scope.launch {
                    decadeBusy = true
                    try {
                        val day = timeMachine
                        if (day != null) {
                            val message = dialDecadeRadio(
                                year = statsTimeMachineYear(day.dayStartTs),
                                isDisabled = { runtime.brainDisabled },
                                radio = { year -> buildDecadeRadio(runtime.surfaceCtx(), year) },
                                playQueue = playQueue,
                            )
                            toast.show(message)
                        }
                    } finally {
                        decadeBusy = false
                    }
                }
            }
        },
        byHour = byHour,
        sessions = sessions,
        topTracks = topTracks,
        onPlayTopTracks = { tracks, index -> onPlay(tracks, index) },
        onShareRewind = { text ->
            scope.launch { shareTextViaHost(host, text, toast) }
        },
        onShareRewindAsync = { text -> shareTextViaHost(host, text, toast) },
        timeMachine = timeMachine,
        timeMachineLoading = timeMachineLoading,
        decadeBusy = decadeBusy,
        resolveArtistPhoto = { name ->
            bestEffortSuspend("stats.artistPhoto", "") { lookupArtistPhoto(name) }
        },
    )
}

private suspend fun createBlendEffect(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    pastedCode: String,
): TasteEffect {
    val effect = createBlendPlaylist(runtime, runtime.profile.value, pastedCode)
    if (effect is TasteEffect.Toast) toast.show(effect.message)
    return effect
}

private suspend fun runLegacyBlend(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    pastedCode: String,
) {
    createBlendEffect(runtime, toast, pastedCode)
}

private suspend fun createBlendPlaylist(
    runtime: TsfContainer.Runtime,
    profile: TasteProfile,
    pastedCode: String,
): TasteEffect {
    val controller = TasteController(initialProfile = profile, now = runtime.now())
    val resolve: suspend (List<String>) -> BlendOutcome? = resolve@{ artistNames ->
        val out = ArrayList<Track>()
        val seen = HashSet<String>()
        val deadline = runtime.now() + TasteDnaConfig.RESOLVE_BUDGET_MS.toLong()
        var partial = false
        for (artist in artistNames) {
            if (out.size >= TasteDnaConfig.BLEND_TRACKS) break
            if (out.isNotEmpty() && runtime.now() > deadline) {
                partial = true
                break
            }
            val name = artist.split(Regex("[,&]"))[0].trim()
            if (name.isEmpty()) continue
            val rows = try {
                runtime.catalog.artistTracks(name, 6)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                NetworkRuntime.bestEffortFailure("taste.blend.artistTracks", t)
                emptyList()
            }
            for (t in SafetyFilter.filterClean(reconcileRecordings(rows))) {
                val key = recordingKey(t)
                if (seen.contains(key) || out.any { it.id == t.id }) continue
                seen.add(key)
                out.add(t)
                if (out.size >= TasteDnaConfig.BLEND_TRACKS) break
            }
        }
        if (out.isEmpty()) return@resolve BlendOutcome(0)
        val saved = try {
            val edition = SimpleDateFormat("MMM d", Locale.US).format(Date(runtime.now()))
            runtime.store.createPlaylist("Taste DNA Blend · $edition", out)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("taste.blend.save", t)
            null
        }
        saved?.let { BlendOutcome(it.tracks.size, partial) }
    }
    return controller.createBlend(pastedCode, resolve)
}

@Composable
fun TsfTasteScreen(
    runtime: TsfContainer.Runtime,
    toast: ToastController,
    onBack: () -> Unit,
    shareHost: PulseShareHost? = null,
) {
    val scope = rememberCoroutineScope()
    val profile by runtime.profile.collectAsState()
    var recommendationsOff by remember { mutableStateOf(runtime.brainDisabled) }
    val dataSaver by runtime.store.dataSaver.collectAsState()
    val host = remember(runtime, shareHost) {
        shareHost ?: AndroidPulseShareHost(
            context = runtime.appContext,
            statusSink = { message -> toast.show(message) },
        )
    }

    val actions = remember(profile, host) {
        val toggleRecommendationsAsync: suspend () -> Unit = {
            val nextDisabled = !runtime.brainDisabled
            runtime.setIntelligenceEnabled(!nextDisabled)
            recommendationsOff = nextDisabled
            toast.show(if (nextDisabled) "RECOMMENDATIONS OFF" else "RECOMMENDATIONS ON")
        }
        val toggleDataSaverAsync: suspend () -> Unit = {
            val next = !runtime.store.getDataSaver()
            runtime.store.setDataSaver(next)
            NetworkRuntime.dataSaverActive = next
            toast.show(if (next) "DATA SAVER ON" else "DATA SAVER OFF")
        }
        // The controller produces the exact TS toast copy on a detached copy
        // of the profile so a failed persistence never mutates live state.
        val feedbackProfile = profile.copy(corrections = Corrections())
        val boostArtistAsync: suspend (String) -> Unit = { name ->
            val feedback = TasteController(initialProfile = feedbackProfile, now = runtime.now())
                .boostArtist(name)
            val message = (feedback as? TasteEffect.Toast)?.message
                ?: "COULD NOT UPDATE TASTE \u2014 TRY AGAIN"
            applyTasteCorrection(toast, message) { runtime.playback.boostArtist(name) }
        }
        val setMutedAsync: suspend (String, Boolean) -> Unit = { name, muted ->
            val feedback = TasteController(initialProfile = feedbackProfile, now = runtime.now())
                .setMuted(name, muted)
            val message = (feedback as? TasteEffect.Toast)?.message
                ?: "COULD NOT UPDATE TASTE \u2014 TRY AGAIN"
            applyTasteCorrection(toast, message) {
                if (muted) runtime.playback.muteArtist(name) else runtime.playback.unmuteArtist(name)
            }
        }
        TasteActions(
            onBack = onBack,
            onShareDna = {
                val controller = TasteController(initialProfile = profile, now = runtime.now())
                when (val effect = controller.shareDna()) {
                    is TasteEffect.Share -> scope.launch {
                        val shared = try {
                            host.shareText(effect.code, effect.title)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (t: Throwable) {
                            NetworkRuntime.bestEffortFailure("taste.shareDna", t)
                            false
                        }
                        if (!shared) toast.show("COULD NOT SHARE YOUR DNA \u2014 TRY AGAIN")
                    }
                    is TasteEffect.Toast -> toast.show(effect.message)
                    else -> {}
                }
            },
            onCreateBlend = { pastedCode -> runLegacyBlend(runtime, toast, pastedCode) },
            onCreateBlendResult = { pastedCode ->
                createBlendEffect(runtime, toast, pastedCode).isBlendCreated()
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
                        is TasteEffect.Exported -> {
                            runtime.kv.set("tsf.tasteExport.v1", effect.json)
                            toast.show("EXPORTED ${effect.json.length / 1024} KB")
                        }
                        else -> {}
                    }
                }
            },
            onToggleRecommendations = { scope.launch { toggleRecommendationsAsync() } },
            onToggleDataSaver = { scope.launch { toggleDataSaverAsync() } },
            onBoostArtist = { name -> scope.launch { boostArtistAsync(name) } },
            onMuteArtist = { name, muted -> scope.launch { setMutedAsync(name, muted) } },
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
            onBoostArtistAsync = boostArtistAsync,
            onMuteArtistAsync = setMutedAsync,
            onToggleRecommendationsAsync = toggleRecommendationsAsync,
            onToggleDataSaverAsync = toggleDataSaverAsync,
        )
    }

    TasteScreen(
        profile = profile,
        actions = actions,
        recommendationsOff = recommendationsOff,
        dataSaver = dataSaver,
    )
}

private suspend fun shareTextViaHost(
    host: PulseShareHost,
    text: String,
    toast: ToastController,
): Boolean {
    val shared = try {
        host.shareText(text)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        NetworkRuntime.bestEffortFailure("share.text", t)
        false
    }
    if (!shared) toast.show("COULD NOT SHARE \u2014 TRY AGAIN")
    return shared
}

private suspend fun applyTasteCorrection(
    toast: ToastController,
    successMessage: String,
    action: suspend () -> Boolean,
): Boolean {
    val persisted = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        NetworkRuntime.bestEffortFailure("taste.correction", t)
        false
    }
    if (persisted) {
        toast.show(successMessage)
    } else {
        toast.show("COULD NOT UPDATE TASTE \u2014 TRY AGAIN")
    }
    return persisted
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
                return runtime.audio.controller.playQueue(
                    rows,
                    startIndex.coerceIn(0, rows.size - 1),
                )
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
