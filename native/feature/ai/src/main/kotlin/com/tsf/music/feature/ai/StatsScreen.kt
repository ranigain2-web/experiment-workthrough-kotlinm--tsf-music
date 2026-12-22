package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.mindbeat.HistoricalDay
import com.tsf.music.core.mindbeat.SessionMemory
import com.tsf.music.core.mindbeat.SessionSnapshot
import com.tsf.music.core.mindbeat.Wrapped as WrappedConfig
import com.tsf.music.core.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val RewindTitleStyle = TextStyle(
    fontFamily = PulseFonts.display,
    fontWeight = FontWeight.W400,
    fontSize = 26.sp,
    lineHeight = 28.sp,
    letterSpacing = (-0.2).sp,
)

private val RewindEmptyTitleStyle = RewindTitleStyle.copy(fontSize = 20.sp, lineHeight = 24.sp)

private val TimeMachineTitleStyle = RewindTitleStyle.copy(
    fontSize = 17.sp,
    lineHeight = 20.sp,
    letterSpacing = 0.sp,
)

private val RowTitleStyle = TextStyle(
    fontFamily = PulseFonts.archivo,
    fontWeight = FontWeight.Bold,
    fontSize = 13.sp,
    letterSpacing = 0.2.sp,
)

private val RadarLabelStyle = TextStyle(
    fontFamily = PulseFonts.spaceMono,
    fontWeight = FontWeight.Bold,
    fontSize = 8.sp,
    letterSpacing = 1.sp,
    textAlign = TextAlign.Center,
)

/** F21 — the audit. Every number comes from the caller's real ledger; no fabricated stats. */
@Composable
fun StatsScreen(
    audit: StatsAudit?,
    rewind: RewindView,
    radar: RadarAxes?,
    topArtists: List<ArtistPlay>,
    onOpenTaste: () -> Unit,
    onShareRadar: (String) -> Unit,
    onDecadeRadio: () -> Unit,
    // F21 presentation completion (defaulted — earlier callers are untouched):
    // the caller supplies the ledger's 24 hour buckets and session snapshots;
    // this screen only renders them and reports interactions through seams.
    byHour: List<Int>? = null,
    sessions: List<SessionSnapshot> = emptyList(),
    resumeBusyId: String? = null,
    onResumeSessionById: (String) -> Unit = {},
    decadeBusy: Boolean = false,
    // F21 visual fidelity (defaulted): top songs, rewind share and Time Machine.
    topTracks: List<StatsTopTrack> = emptyList(),
    onPlayTopTracks: (List<Track>, Int) -> Unit = { _, _ -> },
    onShareRewind: (String) -> Unit = {},
    timeMachine: HistoricalDay? = null,
    timeMachineLoading: Boolean = false,
    /** Awaited radar share seam; sync callers keep using [onShareRadar]. */
    onShareRadarAsync: suspend (String) -> Unit = { onShareRadar(it) },
    /** Awaited rewind-card share seam; sync callers keep using [onShareRewind]. */
    onShareRewindAsync: suspend (String) -> Unit = { onShareRewind(it) },
    /** Top-bar back seam (TS `nav.goBack()`); defaulted for existing callers. */
    onBack: () -> Unit = {},
    /**
     * F21 live artist-photo seam (TS `lookupArtistPhoto`): the top 8 rows look
     * up real photos by name off the paint path; blank or failed results keep
     * the initials stamp. Defaulted to no photo for source-compatible callers.
     */
    resolveArtistPhoto: suspend (String) -> String = { "" },
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var radarSharing by remember { mutableStateOf(false) }
    var rewindSharing by remember { mutableStateOf(false) }
    var artistPhotos by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(topArtists) {
        val names = topArtists.take(8).map { it.artist }.distinct()
        val resolved = coroutineScope {
            names.map { name ->
                async {
                    val photo = try {
                        resolveArtistPhoto(name)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    name to photo?.takeIf { it.isNotBlank() }
                }
            }.awaitAll()
        }
        artistPhotos = resolved.mapNotNull { (name, photo) -> photo?.let { name to it } }.toMap()
    }
    val currentAudit = audit
    AiResponsiveColumn(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(PulseTokens.SPACING_LG.dp),
        ) {
            Brutal(onClick = onBack, shadow = 0.dp, modifier = Modifier.size(38.dp).testTag("stats-back")) {
                MonoText("←", color = PulseColors.ink, bold = true)
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                MonoText("THE 30-DAY AUDIT", color = PulseColors.ink60, bold = true)
            }
            Brutal(onClick = onOpenTaste, shadow = 0.dp, modifier = Modifier.size(38.dp).testTag("stats-taste")) {
                MonoText("◎", color = PulseColors.ink)
            }
        }
        if (currentAudit == null) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                MonoText(STATS_LOADING, color = PulseColors.ink60, bold = true)
            }
        } else {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("stats-scroll")
                .verticalScroll(rememberScrollState())
                .padding(PulseTokens.SPACING_LG.dp),
        ) {
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        OutlineText("The Audit", outline = 1.4.dp, style = PulseTypeStyles.heroDisplay)
        MonoText("YOUR SOUND · FROM THE LEDGER", color = PulseColors.ink60, bold = true)

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        // TS RewindCards owns ONE `busy` ref across all five cards: no stacked
        // share sheets. The button stays pressable, taps are simply ignored.
        RewindSection(rewind) { text ->
            if (!rewindSharing) {
                rewindSharing = true
                scope.launch {
                    try {
                        shareRewindSafely(onShareRewindAsync, text)
                    } finally {
                        rewindSharing = false
                    }
                }
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        AiCard(Modifier.fillMaxWidth().testTag("stats-audit-box")) {
            Row {
                MonoText("30-DAY WINDOW", color = PulseColors.ink, bold = true, modifier = Modifier.weight(1f))
                MonoText("30-SECOND RULE", color = PulseColors.ink, bold = true)
            }
            Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
            Row {
                AuditCell(formatStatsMinutes(currentAudit.minutes), "MINUTES", Modifier.weight(1f))
                AuditCell("${currentAudit.streams}", "STREAMS", Modifier.weight(1f))
                AuditCell("${currentAudit.songs}", "SONGS", Modifier.weight(1f))
            }
            if (currentAudit.streakDays > 0) {
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                MonoText(
                    "${currentAudit.streakDays}-DAY STREAK · ${statsSkipPercent(currentAudit.skipRate)}% SKIP RATE" +
                        if (currentAudit.sessions > 0) " · ${currentAudit.sessions} SESSIONS" else "",
                    color = PulseColors.ink60,
                    bold = true,
                )
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        AiCard(Modifier.fillMaxWidth().testTag("stats-radar")) {
            Row {
                MonoText("TASTE RADAR", color = PulseColors.ink, bold = true, modifier = Modifier.weight(1f))
                if (radar != null && !radarIsEmpty(radar)) {
                    Brutal(
                        onClick = {
                            if (!radarSharing) {
                                radarSharing = true
                                scope.launch {
                                    try {
                                        shareRadarSafely(onShareRadarAsync, radarShareText(radar))
                                    } finally {
                                        radarSharing = false
                                    }
                                }
                            }
                        },
                        enabled = !radarSharing,
                        shadow = 0.dp,
                        modifier = Modifier.testTag("stats-radar-share"),
                    ) {
                        MonoText(
                            if (radarSharing) "SHARING…" else "SHARE",
                            color = PulseColors.ink60,
                            bold = true,
                            size = 9.sp,
                            letterSpacing = 1.6.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
            if (radar == null) {
                MonoText(STATS_RADAR_UNAVAILABLE, color = PulseColors.ink60)
            } else if (radarIsEmpty(radar)) {
                MonoText(STATS_RADAR_COLD, color = PulseColors.ink60)
            } else {
                StatsRadarChart(radar, Modifier.align(Alignment.CenterHorizontally))
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MonoText(STATS_RADAR_FOOT.format(currentAudit.streams), color = PulseColors.ink40)
                }
            }
        }

        if (sessions.isNotEmpty()) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            AiCard(Modifier.fillMaxWidth().testTag("session-memory-card")) {
                MonoText("RESUME A SESSION", color = PulseColors.ink, bold = true)
                sessions.take(SessionMemory.MAX_SNAPSHOTS).forEach { snapshot ->
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    Brutal(
                        onClick = { onResumeSessionById(snapshot.id) },
                        enabled = resumeBusyId == null,
                        modifier = Modifier.fillMaxWidth().testTag("resume-session-${snapshot.id}"),
                    ) {
                        MonoText(
                            if (resumeBusyId == snapshot.id) STATS_BUSY_RESUMING
                            else statsSessionRowLabel(
                                snapshot.vibeLabel,
                                snapshot.seedTrackIds.size,
                                SimpleDateFormat("MMM d", Locale.US).format(Date(snapshot.endedAt)),
                            ),
                            color = PulseColors.ink,
                        )
                    }
                }
            }
        }

        if (!timeMachineLoading) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            if (timeMachine != null) {
                AiCard(Modifier.fillMaxWidth().testTag("time-machine-card")) {
                    MonoText("TIME MACHINE", color = PulseColors.ink, bold = true)
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    Text(
                        statsTimeMachineTitle(timeMachine.dayStartTs).uppercase(Locale.US),
                        style = TimeMachineTitleStyle,
                        color = PulseColors.ink,
                        modifier = Modifier.testTag("time-machine-title"),
                    )
                    Spacer(Modifier.size(4.dp))
                    MonoText(
                        statsTimeMachineSub(timeMachine.minutes, timeMachine.streams),
                        color = PulseColors.ink60,
                        modifier = Modifier.testTag("time-machine-sub"),
                    )
                    timeMachine.topTracks.take(3).forEachIndexed { index, track ->
                        Spacer(Modifier.size(6.dp))
                        MonoText(
                            statsTimeMachineTrackLine(track),
                            color = PulseColors.ink,
                            size = 10.sp,
                            maxLines = 1,
                            modifier = Modifier.testTag("time-machine-track-$index"),
                        )
                    }
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    Brutal(
                        onClick = onDecadeRadio,
                        enabled = !decadeBusy,
                        modifier = Modifier.fillMaxWidth().testTag("decade-radio-btn"),
                    ) {
                        MonoText(
                            statsDecadeButtonLabel(decadeBusy, statsTimeMachineYear(timeMachine.dayStartTs)),
                            color = PulseColors.ink,
                            bold = true,
                        )
                    }
                }
            } else {
                AiCard(Modifier.fillMaxWidth().testTag("time-machine-card")) {
                    MonoText("TIME MACHINE", color = PulseColors.ink, bold = true)
                    Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                    MonoText(
                        "NOT ENOUGH HISTORY YET — THIS CARD FILLS AS THE DAYS STACK UP",
                        color = PulseColors.ink60,
                        modifier = Modifier.testTag("time-machine-empty"),
                    )
                }
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        Brutal(
            onClick = onOpenTaste,
            shadow = 3.dp,
            modifier = Modifier.fillMaxWidth().testTag("stats-dna-card"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MonoText("◎", color = PulseColors.orange, bold = true)
                Column(Modifier.weight(1f)) {
                    Text(
                        "Taste DNA",
                        style = RowTitleStyle,
                        color = PulseColors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MonoText(
                        "See what MINDBEAT believes — and change it",
                        color = PulseColors.ink60,
                        size = 9.sp,
                        maxLines = 1,
                    )
                }
                MonoText("›", color = PulseColors.ink40, bold = true)
            }
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        Kicker("TOP ARTISTS")
        if (topArtists.isEmpty()) {
            MonoText(
                "PLAY SOME MUSIC TO BUILD YOUR TASTE PROFILE",
                color = PulseColors.ink60,
                modifier = Modifier.testTag("stats-empty-artists"),
            )
        } else {
            topArtists.forEachIndexed { index, artist ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 9.dp)
                        .testTag("stats-artist-$index"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MonoText(
                        (index + 1).toString().padStart(2, '0'),
                        color = PulseColors.ink40,
                        bold = true,
                        size = 10.sp,
                        modifier = Modifier.width(24.dp).testTag("stats-artist-rank-$index"),
                    )
                    AiArtwork(
                        uri = artistPhotos[artist.artist],
                        seed = artist.artist,
                        size = 44.dp,
                        initials = artist.artist,
                        modifier = Modifier.testTag("stats-artist-artwork-$index"),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            artist.artist.uppercase(Locale.US),
                            style = RowTitleStyle,
                            color = PulseColors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("stats-artist-name-$index"),
                        )
                        MonoText(
                            statsStreamsLabel(artist.plays),
                            color = PulseColors.ink60,
                            size = 9.sp,
                            modifier = Modifier.padding(top = 2.dp).testTag("stats-artist-plays-$index"),
                        )
                    }
                    if (index == 0) {
                        Text(
                            "\uD83C\uDFC6",
                            color = PulseColors.orange,
                            fontSize = 16.sp,
                            modifier = Modifier.testTag("stats-artist-trophy-0"),
                        )
                    }
                }
            }
        }

        // The ledger's visible proof: 24 local-hour buckets, 30s+ streams only.
        if (byHour != null && byHour.size == 24 && byHour.any { it > 0 }) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            AiCard(Modifier.fillMaxWidth().testTag("stats-clock")) {
                MonoText(STATS_CLOCK_TITLE, color = PulseColors.ink, bold = true)
                MonoText(STATS_CLOCK_SUB, color = PulseColors.ink60)
                Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
                val peak = byHour.max()
                Row(Modifier.fillMaxWidth()) {
                    byHour.forEachIndexed { hour, count ->
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(statsClockHeight(count, peak).dp)
                                    .background(if (statsClockNight(hour)) PulseColors.orange else PulseColors.acid)
                                    .testTag("stats-clock-bar-$hour"),
                            )
                            if (hour % 6 == 0) {
                                MonoText(
                                    hour.toString(),
                                    color = PulseColors.ink40,
                                    modifier = Modifier.testTag("stats-clock-label-$hour"),
                                )
                            } else {
                                Spacer(Modifier.height(12.dp))
                            }
                        }
                    }
                }
            }
        }

        if (topTracks.isNotEmpty()) {
            Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
            Kicker("TOP SONGS")
            val queue = topTracks.map { it.track }
            topTracks.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("stats-track-$index")
                        .clickable { onPlayTopTracks(queue, index) }
                        .padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MonoText(
                        (index + 1).toString().padStart(2, '0'),
                        color = PulseColors.ink40,
                        bold = true,
                        size = 10.sp,
                        modifier = Modifier.width(24.dp).testTag("stats-track-rank-$index"),
                    )
                    AiArtwork(
                        uri = entry.track.artwork,
                        seed = entry.track.id,
                        size = 44.dp,
                        modifier = Modifier.testTag("stats-track-artwork-$index"),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            entry.track.title.uppercase(Locale.US),
                            style = RowTitleStyle,
                            color = PulseColors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("stats-track-title-$index"),
                        )
                        MonoText(
                            "${entry.track.artist.uppercase(Locale.US)} · ${statsStreamsLabel(entry.plays)}",
                            color = PulseColors.ink60,
                            size = 9.sp,
                            modifier = Modifier.padding(top = 2.dp).testTag("stats-track-sub-$index"),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(80.dp))
        }
        }
    }
}

@Composable
private fun AuditCell(number: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(number, style = PulseTypeStyles.heroDisplay, color = PulseColors.ink)
        MonoText(label, color = PulseColors.ink40, bold = true)
    }
}

@Composable
private fun RewindSection(view: RewindView, onShare: (String) -> Unit) {
    when (view.state) {
        RewindState.UNAVAILABLE -> RewindStateCard(
            title = "CAN'T READ THE LEDGER",
            sub = "YOUR REWIND IS SAFE ON THIS DEVICE — REOPEN YOUR SOUND TO TRY AGAIN",
        )
        RewindState.EMPTY -> RewindStateCard(
            title = "NOT ENOUGH LISTENING YET",
            sub = "PLAY ${WrappedConfig.MIN_STREAMS}+ SONGS PAST THE 30-SECOND MARK AND THE REWIND WRITES ITSELF — LOCALLY, NEVER ON A SERVER",
        )
        RewindState.SUMMARY -> {
            val summary = view.summary
            if (summary == null) {
                RewindStateCard(
                    title = "NOT ENOUGH LISTENING YET",
                    sub = "PLAY ${WrappedConfig.MIN_STREAMS}+ SONGS PAST THE 30-SECOND MARK AND THE REWIND WRITES ITSELF — LOCALLY, NEVER ON A SERVER",
                )
            } else {
                RewindSummaryCards(summary, onShare)
            }
        }
    }
}

@Composable
private fun RewindRuleLabel(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = PulseTokens.SPACING_MD.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonoText(text, color = PulseColors.ink60, bold = true, size = 9.5.sp, letterSpacing = 2.2.sp)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(PulseColors.ink16))
    }
}

@Composable
private fun RewindStateCard(title: String, sub: String) {
    Column(Modifier.fillMaxWidth().testTag("stats-rewind")) {
        RewindRuleLabel("MONTHLY REWIND")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .hardShadow(6.dp)
                .background(PulseColors.paper2)
                .border(2.dp, PulseColors.ink)
                .padding(18.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            MonoText("THE REWIND", color = PulseColors.orange, bold = true, size = 8.5.sp, letterSpacing = 2.sp)
            Spacer(Modifier.height(6.dp))
            Text(title, style = RewindEmptyTitleStyle, color = PulseColors.ink)
            Spacer(Modifier.height(8.dp))
            MonoText(sub, color = PulseColors.ink60, size = 9.5.sp, letterSpacing = 0.6.sp, maxLines = 3)
        }
    }
}

@Composable
private fun RewindSummaryCards(summary: WrappedSummary, onShare: (String) -> Unit) {
    val cards = wrappedCardLines(summary)
    val shareText = wrappedShareText(summary)
    Column(Modifier.fillMaxWidth().testTag("stats-rewind")) {
        RewindRuleLabel("MONTHLY REWIND · ON THIS DEVICE")
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            cards.forEachIndexed { index, card ->
                Column(Modifier.width(260.dp).testTag("rewind-card-$index")) {
                    Column(
                        modifier = Modifier
                            .width(260.dp)
                            .height(320.dp)
                            .hardShadow(6.dp)
                            .background(PulseColors.paper2)
                            .border(2.dp, PulseColors.ink)
                            .padding(18.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            MonoText(
                                card.kicker,
                                color = PulseColors.orange,
                                bold = true,
                                size = 8.5.sp,
                                letterSpacing = 2.sp,
                                modifier = Modifier.testTag("rewind-kicker-$index"),
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                card.title.uppercase(Locale.US),
                                style = RewindTitleStyle,
                                color = PulseColors.ink,
                                maxLines = 3,
                                modifier = Modifier.testTag("rewind-title-$index"),
                            )
                            Spacer(Modifier.height(8.dp))
                            MonoText(
                                card.sub,
                                color = PulseColors.ink60,
                                size = 9.5.sp,
                                letterSpacing = 0.6.sp,
                                maxLines = 2,
                                modifier = Modifier.testTag("rewind-sub-$index"),
                            )
                        }
                        MonoText(
                            "TSF REWIND",
                            color = PulseColors.ink40,
                            bold = true,
                            size = 8.sp,
                            letterSpacing = 1.6.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Brutal(
                        onClick = { onShare(shareText) },
                        shadow = 0.dp,
                        modifier = Modifier.fillMaxWidth().testTag("rewind-share-$index"),
                    ) {
                        MonoText("SHARE", color = PulseColors.ink, bold = true, size = 8.5.sp, letterSpacing = 1.4.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsRadarChart(axes: RadarAxes, modifier: Modifier = Modifier) {
    val size = com.tsf.music.core.mindbeat.Radar.CHART_SIZE
    val geo = radarChartGeometry(axes, size.toDouble())
    Box(modifier.size(size.dp).testTag("taste-radar")) {
        geo.spokes.forEachIndexed { index, edge ->
            RadarEdgeBox(edge, 1.dp, PulseColors.ink16, Modifier.testTag("taste-radar-spoke-$index"))
        }
        geo.frameEdges.forEachIndexed { index, edge ->
            RadarEdgeBox(edge, 2.dp, PulseColors.ink, Modifier.testTag("taste-radar-frame-$index"))
        }
        geo.dataEdges.forEachIndexed { index, edge ->
            RadarEdgeBox(edge, 2.5.dp, PulseColors.orange, Modifier.testTag("taste-radar-data-$index"))
        }
        geo.data.forEachIndexed { index, point ->
            Box(
                Modifier
                    .offset((point.x - 3.5).dp, (point.y - 3.5).dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(PulseColors.orange)
                    .border(1.5.dp, PulseColors.ink, CircleShape)
                    .testTag("taste-radar-dot-$index"),
            )
        }
        geo.frame.forEachIndexed { index, point ->
            val placement = radarLabelPlacement(point, size.toDouble())
            Box(
                Modifier
                    .offset(placement.left.dp, placement.top.dp)
                    .width(40.dp)
                    .testTag("taste-radar-label-$index"),
            ) {
                Text(
                    RADAR_AXIS_LABELS[index],
                    color = PulseColors.ink60,
                    style = RadarLabelStyle,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun RadarEdgeBox(edge: RadarEdge, thickness: Dp, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .offset(edge.left.dp, edge.top.dp)
            .width(edge.width.dp)
            .height(thickness)
            .graphicsLayer { rotationZ = edge.rotate.toFloat() }
            .background(color),
    )
}
