package com.tsf.music

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.tsf.music.core.designsystem.PulseTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val bootAtMs = SystemClock.elapsedRealtime()
        super.onCreate(savedInstanceState)
        // P0 #3 / A47: install the real network+persistence graph and fetch the
        // true network kind exactly once at setup (TS PlayerProvider.tsx:260).
        TsfContainer.init(applicationContext)
        lifecycleScope.launch { TsfContainer.get().refreshAtBoot() }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        setContent {
            PulseTheme {
                TsfApp()
            }
        }
        // F32: [TSF-PERF] cold-start marker (lab latency metric).
        Log.i("TSF-PERF", "cold_start ${SystemClock.elapsedRealtime() - bootAtMs}ms")
    }
}
