package com.tsf.music.feature.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tsf.music.core.designsystem.Brutal
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTokens
import com.tsf.music.core.designsystem.PulseTypeStyles
import com.tsf.music.core.mindbeat.GenreExplorer as GenreCfg
import kotlinx.coroutines.launch
import java.util.Locale

const val GENRE_EXPLORER_TITLE = "Genre Explorer"
const val GENRE_EXPLORER_INSTRUCTIONS = "DRAG TO PAN · PINCH TO ZOOM · TAP A BUBBLE TO PLAY"
const val GENRE_EXPLORER_FOOTER = "SAME SEED, SAME MAP — THE TAXONOMY IS THE APP\u2019S GENRE TRUTH (GENRE PRIORS)"

/** Optional bitmap loader injected by the app (no Coil dependency in this library). */
interface GenreImageLoader {
    @Composable
    fun Render(uri: String, genre: String, size: Dp, modifier: Modifier)
}

val LocalGenreImageLoader = staticCompositionLocalOf<GenreImageLoader?> { null }

/** Long-lived busy flag (a plain field survives recomposition like the TS ref). */
private class GenrePlayFlag {
    var busy: Boolean = false
}

/**
 * F26 — the seeded bubble map. Placement is pure; the map owns every touch:
 * drag pans with cumulative damping, pinch clamps zoom [0.6, 3], release
 * classifies a tap (≤6dp, ≤500ms) and hit-tests through the same transform
 * used for rendering. Tapped genres route to the caller's clean search.
 * Artwork probes run after paint once per genre per app run (misses cached).
 */
@Composable
fun GenreExplorerScreen(
    bubbles: List<GenreBubble>,
    onGenreTap: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    artSource: GenreArtSource? = null,
    artCache: MutableMap<String, String> = GenreArtRunCache.entries,
    playSource: GenrePlaySource? = null,
    onToast: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val currentOnTap by rememberUpdatedState(onGenreTap)
    val currentPlaySource by rememberUpdatedState(playSource)
    val currentOnToast by rememberUpdatedState(onToast)
    val playFlag = remember { GenrePlayFlag() }
    var loadingGenre by remember { mutableStateOf<String?>(null) }
    var zoomState by remember { mutableStateOf(1.0) }
    var panState by remember { mutableStateOf(PanOffset(0.0, 0.0)) }
    val viewport = GenreCfg.VIEWPORT.toDouble()

    val handleGenreTap: (String) -> Unit = { genre ->
        val source = currentPlaySource
        if (source == null) {
            // Shell callers without catalog seams keep the clean-search callback.
            currentOnTap(genre)
        } else if (!playFlag.busy) {
            playFlag.busy = true
            loadingGenre = genre
            scope.launch {
                try {
                    currentOnToast(playGenreSelection(genre, source))
                } finally {
                    loadingGenre = null
                    playFlag.busy = false
                }
            }
        }
    }
    val currentHandleTap by rememberUpdatedState(handleGenreTap)

    AiResponsiveColumn(
        modifier = modifier
            .fillMaxSize()
            .background(PulseColors.paper)
            .padding(PulseTokens.SPACING_LG.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PulseTokens.SPACING_MD.dp),
        ) {
            Brutal(onClick = onBack, shadow = 0.dp, modifier = Modifier.size(38.dp).testTag("genre-back")) {
                Text("←", color = PulseColors.ink, style = PulseTypeStyles.headline)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(GENRE_EXPLORER_TITLE, style = PulseTypeStyles.headline, color = PulseColors.ink)
                MonoText(GENRE_EXPLORER_INSTRUCTIONS, color = PulseColors.ink60)
            }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_MD.dp))
        Box(
            modifier = Modifier
                .size(GenreCfg.VIEWPORT.dp)
                .background(PulseColors.paper2)
                .border(PulseTokens.BORDER_HARD.dp, PulseColors.ink)
                .clipToBounds()
                .testTag("genre-map-viewport")
                .pointerInput(bubbles) {
                    val pxPerDp = density.toDouble()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val gesture = GenreMapGesture(
                            bubbles = bubbles,
                            viewport = viewport,
                            initialZoom = zoomState,
                            initialPan = panState,
                        )
                        val active = LinkedHashMap<Long, MapPoint>()
                        val downPoint = MapPoint(
                            down.position.x / pxPerDp,
                            down.position.y / pxPerDp,
                        )
                        gesture.down(down.id.value, downPoint, down.uptimeMillis)
                        active[down.id.value] = downPoint
                        while (true) {
                            val event = awaitPointerEvent()
                            val lifted = ArrayList<Pair<Long, androidx.compose.ui.input.pointer.PointerInputChange>>()
                            var moved = false
                            for (change in event.changes) {
                                val id = change.id.value
                                val point = MapPoint(
                                    change.position.x / pxPerDp,
                                    change.position.y / pxPerDp,
                                )
                                if (change.pressed) {
                                    val previous = active[id]
                                    if (previous == null) {
                                        // Every pointer down joins the tracker, so a
                                        // pinch lift/tap gate knows all starts and the
                                        // remaining finger pans from its own down point.
                                        gesture.down(id, point, change.uptimeMillis)
                                        moved = true
                                    } else if (previous != point) {
                                        moved = true
                                    }
                                    active[id] = point
                                } else if (active.containsKey(id)) {
                                    active.remove(id)
                                    lifted.add(id to change)
                                }
                            }
                            for ((id, change) in lifted) {
                                val hit = gesture.lift(
                                    id = id,
                                    point = MapPoint(
                                        change.position.x / pxPerDp,
                                        change.position.y / pxPerDp,
                                    ),
                                    timeMs = change.uptimeMillis,
                                )
                                if (hit != null) currentHandleTap(hit.genre)
                            }
                            if (active.isEmpty()) break
                            if (moved) {
                                gesture.move(active)
                                zoomState = gesture.zoom
                                panState = gesture.pan
                            }
                        }
                    }
                },
        ) {
            bubbles.forEach { bubble ->
                val placed = mapToScreen(bubble, zoomState, panState.x, panState.y, viewport)
                GenreBubbleNode(
                    bubble = bubble,
                    placed = placed,
                    artSource = artSource,
                    artCache = artCache,
                    loading = loadingGenre == bubble.genre,
                    onTap = { currentHandleTap(bubble.genre) },
                )
            }
        }
        Spacer(Modifier.size(PulseTokens.SPACING_SM.dp))
        MonoText(GENRE_EXPLORER_FOOTER, color = PulseColors.ink40, modifier = Modifier.testTag("genre-map-footer"))
    }
}

@Composable
private fun GenreBubbleNode(
    bubble: GenreBubble,
    placed: ScreenBox,
    artSource: GenreArtSource?,
    artCache: MutableMap<String, String>,
    loading: Boolean,
    onTap: () -> Unit,
) {
    val tooSmall = placed.size < GenreCfg.ART_MIN_SIZE
    var uri by remember(bubble.genre) { mutableStateOf(cachedGenreArt(artCache, bubble.genre).uri) }
    val opacity = (GenreCfg.BUBBLE_OPACITY_BASE + GenreCfg.BUBBLE_OPACITY_SPAN * bubble.energy)
        .coerceIn(0.0, 1.0).toFloat()

    LaunchedEffect(bubble.genre, tooSmall, artSource) {
        if (!tooSmall && artSource != null && cachedGenreArt(artCache, bubble.genre).needsProbe) {
            val loaded = probeGenreArt(artCache, bubble.genre, artSource)
            if (loaded.isNotEmpty()) uri = loaded
        }
    }

    Box(
        modifier = Modifier
            .offset(x = placed.left.dp, y = placed.top.dp)
            .size(placed.size.dp)
            .graphicsLayer { alpha = opacity }
            .background(PulseColors.paper, CircleShape)
            .border(2.dp, PulseColors.ink, CircleShape)
            .clip(CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = "Play ${bubble.genre}"
                onClick(label = "Play ${bubble.genre}") {
                    onTap()
                    true
                }
            }
            .testTag("genre-${bubble.genre}"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (!tooSmall && uri.isNotEmpty()) {
                val loader = LocalGenreImageLoader.current
                val artSize = placed.size.coerceAtMost(GenreCfg.ART_MIN_SIZE.toDouble()).dp
                val artModifier = Modifier.testTag("genre-art-${bubble.genre}")
                if (loader != null) {
                    loader.Render(uri, bubble.genre, artSize, artModifier)
                } else {
                    Box(
                        modifier = artModifier
                            .size(artSize)
                            .background(PulseColors.paperDeep),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("♪", color = PulseColors.ink60, style = PulseTypeStyles.caption)
                    }
                }
            }
            Text(
                text = bubble.genre.uppercase(Locale.ROOT),
                color = PulseColors.ink,
                style = PulseTypeStyles.caption,
                maxLines = 2,
            )
            if (loading) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(10.dp)
                        .border(2.dp, PulseColors.orange, CircleShape)
                        .testTag("genre-loading-${bubble.genre}"),
                )
            }
        }
    }
}
