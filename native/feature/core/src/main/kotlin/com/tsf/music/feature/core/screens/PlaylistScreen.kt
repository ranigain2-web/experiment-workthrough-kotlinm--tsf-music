package com.tsf.music.feature.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.CssColor
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.Playlist
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.Artwork
import com.tsf.music.feature.core.components.ToastController
import com.tsf.music.feature.core.components.ToastHost
import com.tsf.music.feature.core.contracts.PulseCrateSource
import com.tsf.music.feature.core.theme.PaletteMath
import com.tsf.music.feature.core.ui.SongRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * PULSE crate detail. Persists pin BEFORE the truthful toast, reloads after
 * pin/remove so the UI reflects the store, and shows an honest empty state.
 */
@Composable
fun PlaylistScreen(
    source: PulseCrateSource,
    playlistId: String,
    onBack: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    modifier: Modifier = Modifier,
    toast: ToastController? = null,
) {
    val scope = rememberCoroutineScope()
    val toastController = toast ?: remember { ToastController() }
    var playlist by remember(playlistId) { mutableStateOf<Playlist?>(null) }
    var loaded by remember(playlistId) { mutableStateOf(false) }
    var reloadKey by remember(playlistId) { mutableIntStateOf(0) }

    LaunchedEffect(playlistId, reloadKey) {
        try {
            playlist = source.getPlaylist(playlistId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            playlist = null
        } finally {
            loaded = true
        }
    }

    fun removeTrack(trackId: String) {
        scope.launch {
            val ok = try {
                source.removeTrackFromPlaylist(playlistId, trackId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                toastController.show("COULD NOT REMOVE THAT TRACK", "alert-outline")
                return@launch
            }
            toastController.show("STRUCK FROM THE CRATE", "remove-circle-outline")
            reloadKey += 1
        }
    }

    fun togglePin() {
        val current = playlist ?: return
        val next = (current.pinnedAt ?: 0L) == 0L
        scope.launch {
            val ok = try {
                source.setPlaylistPinned(playlistId, next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                false
            }
            if (!ok) {
                toastController.show("COULD NOT UPDATE THE CRATE", "alert-outline")
                return@launch
            }
            toastController.show(
                if (next) "PINNED TO YOUR CRATES" else "REMOVED FROM YOUR CRATES",
                if (next) "heart" else "heart-outline",
            )
            reloadKey += 1
        }
    }

    val p = playlist
    val wash: Color = when {
        p?.aiGenerated == true -> CssColor.parse(PaletteMath.withAlpha(PulseColors.ACID, 0.35))
        else -> CssColor.parse(PaletteMath.withAlpha(PaletteMath.fallbackPalette("playlist-$playlistId").wash, 0.5))
    }

    Box(modifier = modifier.fillMaxSize().background(PulseColors.paper).testTag("playlist-screen")) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(Brush.verticalGradient(0f to wash, 0.8f to PulseColors.paper)),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 160.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(PulseColors.paper)
                        .border(2.dp, PulseColors.ink)
                        .clickable(onClick = onBack)
                        .testTag("playlist-back")
                        .semantics { contentDescription = "Back" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("\u2039", color = PulseColors.ink, fontSize = 22.sp)
                }
                MonoText(
                    if (p?.aiGenerated == true) "MINDBEAT DISPATCH" else "YOUR CRATE",
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                    size = 9.5.sp,
                    color = PulseColors.ink60,
                    bold = true,
                    letterSpacing = 2.sp,
                )
                Spacer(Modifier.size(38.dp))
            }

            if (!loaded) {
                MonoText(
                    "PULLING THE CRATE\u2026",
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp).testTag("playlist-loading"),
                    size = 9.5.sp,
                    color = PulseColors.ink60,
                    bold = true,
                )
            } else if (p == null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp).testTag("playlist-not-found"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MonoText("THIS CRATE COULD NOT BE FOUND", size = 11.sp, color = PulseColors.ink, bold = true)
                    MonoText(
                        "IT MAY HAVE BEEN DELETED \u2014 GO BACK TO YOUR CRATES",
                        modifier = Modifier.padding(top = 6.dp),
                        size = 9.5.sp,
                        color = PulseColors.ink60,
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (p.aiGenerated) {
                        Box(
                            modifier = Modifier
                                .size(180.dp)
                                .background(PulseColors.acid)
                                .border(2.dp, PulseColors.ink)
                                .testTag("playlist-ai-art"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("\u2726", color = PulseColors.ink, fontSize = 42.sp)
                        }
                    } else {
                        Box(modifier = Modifier.size(180.dp).hardShadow(6.dp, PulseColors.ink)) {
                            Artwork(
                                uri = p.tracks.firstOrNull()?.artwork.orEmpty(),
                                seed = p.id,
                                size = 180.dp,
                                bordered = false,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = p.name.uppercase(Locale.ROOT),
                        color = PulseColors.ink,
                        fontFamily = PulseFonts.display,
                        fontSize = 25.sp,
                    )
                    val promptText = p.prompt
                    MonoText(
                        "CRATE \u00B7 ${p.tracks.size} SONGS" +
                            (if (!promptText.isNullOrBlank()) " \u00B7 FROM \"${promptText.uppercase(Locale.ROOT)}\"" else ""),
                        modifier = Modifier.padding(top = 4.dp),
                        size = 10.sp,
                        color = PulseColors.ink60,
                        letterSpacing = 1.sp,
                        maxLines = 2,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .background(PulseColors.paper2)
                                .border(2.dp, PulseColors.ink)
                                .clickable { togglePin() }
                                .testTag("crate-pin")
                                .semantics { contentDescription = if (p.pinnedAt != null) "Unpin crate" else "Pin crate" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (p.pinnedAt != null) "\u2665" else "\u2661",
                                color = PulseColors.ink,
                                fontSize = 18.sp,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .background(PulseColors.acid)
                                    .border(2.dp, PulseColors.ink)
                                    .clickable(enabled = p.tracks.isNotEmpty()) {
                                        onPlay(p.tracks.reversed(), 0)
                                    }
                                    .testTag("playlist-shuffle")
                                    .semantics { contentDescription = "Shuffle" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("\u21C4", color = PulseColors.ink, fontSize = 18.sp)
                            }
                            Brutal(
                                onClick = { if (p.tracks.isNotEmpty()) onPlay(p.tracks, 0) },
                                enabled = p.tracks.isNotEmpty(),
                                shadow = 4.dp,
                                onInk = true,
                                modifier = Modifier.testTag("playlist-play"),
                            ) {
                                Box(
                                    modifier = Modifier.size(52.dp).background(PulseColors.ink),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("\u25B6", color = PulseColors.acid, fontSize = 21.sp)
                                }
                            }
                        }
                    }
                }

                if (p.tracks.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp).testTag("playlist-empty"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        MonoText("\u25A1", size = 28.sp, color = PulseColors.ink40)
                        Text(
                            "THIS CRATE IS EMPTY",
                            modifier = Modifier.padding(top = 8.dp),
                            color = PulseColors.ink,
                            fontFamily = PulseFonts.display,
                            fontSize = 17.sp,
                        )
                        MonoText(
                            "SEARCH FOR SONGS AND USE \"ADD TO PLAYLIST\" FROM A LONG-PRESS",
                            modifier = Modifier.padding(top = 6.dp),
                            size = 10.sp,
                            color = PulseColors.ink60,
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                        p.tracks.forEachIndexed { i, track ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.weight(1f)) {
                                    SongRow(
                                        index = i,
                                        title = track.title,
                                        artist = track.artist,
                                        onPress = { onPlay(p.tracks, i) },
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clickable { removeTrack(track.id) }
                                        .padding(10.dp)
                                        .testTag("crate-remove-${track.id}")
                                        .semantics { contentDescription = "Remove ${track.title}" },
                                ) {
                                    Text("\u2296", color = PulseColors.ink40, fontSize = 18.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        ToastHost(controller = toastController)
    }
}
