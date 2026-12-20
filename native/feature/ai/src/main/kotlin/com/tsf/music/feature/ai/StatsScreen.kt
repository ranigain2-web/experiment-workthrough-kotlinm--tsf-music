package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.Kicker
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.OutlineText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.SessionMemory
import com.tsf.music.core.mindbeat.SessionSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** F21 — the audit. Every number comes from the caller's real ledger; no fabricated stats. */
@Composable
fun StatsScreen(
    audit: StatsAudit?,
    rewind: RewindView,
    radar: RadarAxes?,
    topArtists: List<ArtistPlay>,
    onOpenTaste: () -> Unit,
    onShareRadar: (String) -> Unit,
    onResumeSession: () -> Unit,
    onDecadeRadio: () -> Unit,
    // F21 presentation completion (defaulted — earlier callers are untouched):
    // the caller supplies the ledger's 24 hour buckets and session snapshots;
    // this screen only renders them and reports interactions through seams.
    byHour: List<Int>? = null,
    sessions: List<SessionSnapshot> = emptyList(),
    resumeBusyId: String? = null,
    onResumeSessionById: (String) -> Unit = {},
    decadeYear: Int? = null,
    decadeBusy: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .verticalScroll(rememberScrollState())
            .padding(PulseTokens.SPACING_LG.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(PulseColors.orange))
            Spacer(Modifier.size(8.dp))
            MonoText("THE 30-DAY AUDIT", color = PulseColors.ink60, bold = true, modifier = Modifier.weight(1f))
            Brutal(onClick = onOpenTaste, shadow = 0.dp, modifier = Modifier.size(38.dp).testTag("stats-taste")) {
                MonoText("◎", color = PulseColors.ink)
            }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        OutlineText("The Audit", outline = 1.4.dp, style = PulseTypeStyles.heroDisplay)
        MonoText("YOUR SOUND · FROM THE LEDGER", color = PulseColors.ink60, bold = true)

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        RewindCard(rewind)

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        AiCard(Modifier.fillMaxWidth().testTag("stats-audit-box")) {
            Row {
                MonoText("30-DAY WINDOW", color = PulseColors.ink, bold = true, modifier = Modifier.weight(1f))
                MonoText("30-SECOND RULE", color = PulseColors.ink, bold = true)
            }
            Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
            Row {
                AuditCell("${audit?.minutes ?: 0}", "MINUTES", Modifier.weight(1f))
                AuditCell("${audit?.streams ?: 0}", "STREAMS", Modifier.weight(1f))
                AuditCell("${audit?.songs ?: 0}", "SONGS", Modifier.weight(1f))
            }
            if (audit != null && audit.streakDays > 0) {
                Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
                MonoText(
                    "${audit.streakDays}-DAY STREAK · ${(audit.skipRate * 100).toInt()}% SKIP RATE" +
                        if (audit.sessions > 0) " · ${audit.sessions} SESSIONS" else "",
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
                    Brutal(onClick = { onShareRadar(radarShareText(radar)) }, shadow = 0.dp, modifier = Modifier.testTag("stats-radar-share")) {
                        MonoText("SHARE", color = PulseColors.ink, bold = true)
                    }
                }
            }
            Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
            if (radar == null) {
                MonoText(STATS_RADAR_UNAVAILABLE, color = PulseColors.ink60)
            } else if (radarIsEmpty(radar)) {
                MonoText(STATS_RADAR_COLD, color = PulseColors.ink60)
            } else {
                RADAR_AXIS_ORDER.forEach { axis ->
                    val value = when (axis) {
                        "energy" -> radar.energy
                        "valence" -> radar.valence
                        "diversity" -> radar.diversity
                        "discovery" -> radar.discovery
                        "loyalty" -> radar.loyalty
                        else -> radar.eraSpread
                    }
                    AiWeightBar(value.toFloat(), Modifier.fillMaxWidth().padding(vertical = 2.dp))
                }
                MonoText(STATS_RADAR_FOOT.format(audit?.streams ?: 0), color = PulseColors.ink40)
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

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        Kicker("SESSION MEMORY")
        if (sessions.isEmpty()) {
            Brutal(onClick = onResumeSession, modifier = Modifier.fillMaxWidth().testTag("stats-resume")) {
                MonoText("RESUME A SESSION", color = PulseColors.ink, bold = true)
            }
        } else {
            AiCard(Modifier.fillMaxWidth().testTag("stats-session-memory")) {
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
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        Brutal(
            onClick = onDecadeRadio,
            enabled = !decadeBusy,
            modifier = Modifier.fillMaxWidth().testTag("stats-decade"),
        ) {
            MonoText(
                when {
                    decadeBusy -> STATS_BUSY_DIALING
                    decadeYear != null -> "PLAY THE SOUND OF $decadeYear"
                    else -> "PLAY THE SOUND OF A DECADE"
                },
                color = PulseColors.ink,
                bold = true,
            )
        }

        Spacer(Modifier.size(PulseTokens.SPACING_LG.dp))
        Kicker("TOP ARTISTS")
        topArtists.take(8).forEachIndexed { index, artist ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("stats-artist-$index"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MonoText("${artist.plays} STREAMS", color = PulseColors.ink60, modifier = Modifier.weight(1f))
                Text(artist.artist, style = PulseTypeStyles.body, color = PulseColors.ink)
            }
        }
        Spacer(Modifier.height(80.dp))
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
private fun RewindCard(view: RewindView) {
    AiCard(Modifier.fillMaxWidth().testTag("stats-rewind")) {
        when (view.state) {
            RewindState.UNAVAILABLE -> MonoText("THE LEDGER IS UNAVAILABLE — NO REWIND THIS MONTH", color = PulseColors.ink60)
            RewindState.EMPTY -> MonoText("NOT ENOUGH LISTENING YET — THE REWIND NEEDS 30-SECOND STREAMS", color = PulseColors.ink60)
            RewindState.SUMMARY -> {
                val s = view.summary!!
                MonoText("MONTHLY REWIND · ${s.streams} STREAMS", color = PulseColors.ink, bold = true)
                MonoText("${s.minutes} MINUTES · ${s.streakDays}-DAY STREAK", color = PulseColors.ink60)
                MonoText(s.topArtist?.artist ?: "The ledger is listening", color = PulseColors.ink60)
            }
        }
    }
}
