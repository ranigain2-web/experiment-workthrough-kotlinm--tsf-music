package com.tsf.music

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.content.res.ResourcesCompat
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * F7 — fonts-ready gate: the app renders nothing (only the paper surface)
 * until all seven bundled PULSE TTF resources are proven loadable, then marks
 * `fonts-ready`. If a bundled resource ever fails to load, the gate logs the
 * honest fallback and still opens the app with the platform fallback face
 * rather than trapping the user on a blank screen.
 */
private enum class FontGateState { LOADING, READY, FALLBACK }

private suspend fun preloadPulseFonts(context: Context): Boolean = withContext(Dispatchers.IO) {
    PulseFonts.LOADED_FONT_RES_IDS.all { id ->
        ResourcesCompat.getFont(context, id) != null
    }
}

@Composable
fun PulseFontsGate(
    loadFonts: suspend (Context) -> Boolean = ::preloadPulseFonts,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(FontGateState.LOADING) }
    LaunchedEffect(Unit) {
        val ready = try {
            loadFonts(context)
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            Log.w("PULSE-FONTS", "font-load-failed", t)
            false
        }
        if (ready) {
            Log.i("PULSE-FONTS", "fonts-ready")
            state = FontGateState.READY
        } else {
            Log.w("PULSE-FONTS", "fonts-fallback")
            state = FontGateState.FALLBACK
        }
    }
    when (state) {
        FontGateState.LOADING -> Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PulseColors.paper)
                .testTag("fonts-loading"),
        )
        FontGateState.READY -> Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("fonts-ready"),
        ) { content() }
        FontGateState.FALLBACK -> Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("fonts-fallback"),
        ) { content() }
    }
}
