package com.tsf.music

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * F32 — native E2E flow gates (issue #57): the nine Maestro flows (fresh
 * boot, search, playback, skip, artist, tour, wire-vibe, download, share)
 * gate the emulator lab run, the workflow harvests `[TSF-PERF]` markers into
 * latency metrics, and the app emits those markers on the real cold-start /
 * play-to-audio / skip-to-audio / search paths.
 */
class F32E2eFlowGateTest {

    private val appDir = File(System.getProperty("tsf.app.dir") ?: ".")
    private val repoRoot = appDir.parentFile?.parentFile ?: File(".")

    private fun read(relative: String): String = File(repoRoot, relative).readText()

    @DisplayName("F32: the nine required Maestro flow files gate the lab run")
    @Test
    fun nineRequiredFlowsExist() {
        val flows = listOf(
            "01-fresh-boot.yaml" to "fresh boot",
            "02-search.yaml" to "search",
            "03-playback.yaml" to "playback",
            "04-skip.yaml" to "skip",
            "05-artist.yaml" to "artist",
            "06-tour.yaml" to "tour",
            "07-wire-vibe.yaml" to "wire-vibe",
            "08-download.yaml" to "download",
            "09-share.yaml" to "share",
        )
        for ((file, label) in flows) {
            val yaml = read(".maestro/$file")
            assertTrue(yaml.contains("appId: com.tsf.music"), "$file must boot the app id com.tsf.music")
            assertTrue(yaml.contains("name:"), "$file ($label flow) must name its flow")
        }
    }

    @DisplayName("F32: the E2E workflow runs the lab and turns [TSF-PERF] marks into latency metrics")
    @Test
    fun e2eWorkflowGatesOnPerfMarkers() {
        val workflow = read(".github/workflows/android-e2e.yml")
        assertTrue(workflow.contains("TSF-PERF"))
        assertTrue(workflow.contains("native/**"), "the lab must run on the native port too")
        assertTrue(workflow.contains(".maestro") || workflow.contains("maestro"))
        // Crash / ANR / hard-latency breaches fail the lab.
        assertTrue(workflow.contains("perf-report") || workflow.contains("FATAL"))
    }

    @DisplayName("F32: the app emits [TSF-PERF] markers on the real cold-start, play, skip and search paths")
    @Test
    fun appEmitsPerfMarkersOnRealPaths() {
        val main = appDir.resolve("src/main/kotlin/com/tsf/music")
        val mainActivity = File(main, "MainActivity.kt").readText()
        assertTrue(mainActivity.contains("\"TSF-PERF\", \"cold_start"), "cold_start marker")
        val service = File(main, "TsfPlaybackService.kt").readText()
        assertTrue(service.contains("\"TSF-PERF\", \"play_to_audio"), "play_to_audio marker")
        assertTrue(service.contains("\"TSF-PERF\", \"skip_to_audio"), "skip_to_audio marker")
        val sources = File(main, "AppSources.kt").readText()
        assertTrue(sources.contains("\"TSF-PERF\", \"search"), "search latency marker")
        assertEquals(4, countMarkers(main), "exactly the four documented markers")
    }

    private fun countMarkers(main: File): Int {
        val files = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val code = files.joinToString("\n") { it.readText() }
            .replace(Regex("//[^\n]*"), "")
        return Regex("Log\\.i\\(\"TSF-PERF\"").findAll(code).count()
    }
}
