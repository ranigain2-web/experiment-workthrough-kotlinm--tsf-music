package com.tsf.music

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * F32 — native E2E flow gates (issue #57): the nine Maestro flows (fresh
 * boot, search, playback, skip, artist, tour, wire-vibe, download, share)
 * gate the lab run, `scripts/e2e/parse_perf.py` turns `[TSF-PERF]` marks
 * into latency metrics and fails on crash/ANR/hard-ceiling breaches, and the
 * app emits parser-compatible marks on the real cold-start / play-request /
 * skip-request / audio-playing / search paths.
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

    @DisplayName("F32: the lab script runs the nine flows and fails the run on breach exits")
    @Test
    fun labScriptGatesFlowSetAndPerfVerdict() {
        val lab = read("scripts/e2e/run_lab.sh")
        assertTrue(
            lab.contains("REQUIRED=(01-fresh-boot 02-search 03-playback 04-skip 05-artist 06-tour)"),
            "required flows must be the first six",
        )
        assertTrue(
            lab.contains("STRETCH=(07-wire-vibe 08-download 09-share)"),
            "stretch flows must be the remaining three",
        )
        assertTrue(lab.contains("maestro test"), "the lab must drive the .maestro flows")
        assertTrue(lab.contains("scripts/e2e/parse_perf.py"), "the lab must run the perf parser")
        assertTrue(lab.contains("-eq 2") && lab.contains("exit 1"), "a parser breach must fail the lab")
        // The lab drives the NATIVE Kotlin APK — the same debug form the
        // nightly-kotlin-debug release ships (issue #57's native-lab bar).
        assertTrue(
            lab.contains("APK=\"native/app/build/outputs/apk/debug/app-debug.apk\""),
            "the lab must install the native Gradle-built APK",
        )
        // The checked-in E2E workflow dispatches the lab script, builds the
        // native APK through the Gradle gate and watches the flow/script paths.
        val workflow = read(".github/workflows/android-e2e.yml")
        assertTrue(workflow.contains("./scripts/e2e/run_lab.sh"))
        assertTrue(workflow.contains(".maestro/**"))
        assertTrue(workflow.contains("scripts/e2e/**"))
        assertTrue(workflow.contains("native/**"), "the lab must run on native changes")
        assertTrue(workflow.contains("native/gradlew"), "the lab must build the native Gradle project")
        assertTrue(workflow.contains("testDebugUnitTest assembleDebug"), "a red suite must stop the lab before the emulator burns")
    }

    private fun logLine(mark: String): String = "I/TSF-PERF( 4242): $mark"

    private fun runParser(
        logcat: String,
        amStart: String = "TotalTime: 4200\n",
    ): Pair<Int, String> {
        val script = File(repoRoot, "scripts/e2e/parse_perf.py")
        assertTrue(script.isFile, "parse_perf.py must exist at ${script.absolutePath}")
        val dir = Files.createTempDirectory("tsf-f32-perf").toFile()
        try {
            val log = File(dir, "logcat.txt").apply { writeText(logcat) }
            val am = File(dir, "amstart.txt").apply { writeText(amStart) }
            val out = File(dir, "perf-report.json")
            val process = ProcessBuilder(
                "python3",
                script.absolutePath,
                log.absolutePath,
                "--amstart",
                am.absolutePath,
                "--out",
                out.absolutePath,
            ).directory(repoRoot).redirectErrorStream(true).start()
            val stdout = process.inputStream.bufferedReader().readText()
            val exit = process.waitFor()
            return exit to if (out.isFile) out.readText() else stdout
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun p50Of(report: String, metric: String): String? =
        Regex("\"$metric\"\\s*:\\s*\\{[^}]*\"p50_s\"\\s*:\\s*([0-9.]+)")
            .find(report)?.groupValues?.get(1)

    @DisplayName("F32: [TSF-PERF] marks become the four latency metrics (cold start · play→audio · skip→audio · search)")
    @Test
    fun parserTurnsPerfMarksIntoLatencyMetrics() {
        val log = listOf(
            PerfMark.format(1000, "cold-start", "700ms"),
            PerfMark.format(1100, "play-request"),
            PerfMark.format(1750, "audio-playing"),
            PerfMark.format(2000, "search-run"),
            PerfMark.format(2450, "search-results", "12"),
            PerfMark.format(3000, "skip-request"),
            PerfMark.format(3400, "audio-playing"),
        ).joinToString("\n", transform = ::logLine)
        val (exit, report) = runParser("$log\n")
        assertEquals(0, exit, report)
        assertEquals("4.2", p50Of(report, "cold_start"), report)
        assertEquals("0.65", p50Of(report, "time_to_audio"), report)
        assertEquals("0.4", p50Of(report, "skip_latency"), report)
        assertEquals("0.45", p50Of(report, "search_latency"), report)
        assertEquals(4, Regex("\"verdict\"\\s*:\\s*\"PASS\"").findAll(report).count(), report)
        assertEquals(1, Regex("\"fatal_crash_lines\"\\s*:\\s*0").findAll(report).count(), report)
    }

    @DisplayName("F32: crashes, ANRs and hard-latency breaches fail the lab run")
    @Test
    fun breachesFailTheLab() {
        val healthy = listOf(
            PerfMark.format(1000, "play-request"),
            PerfMark.format(1500, "audio-playing"),
            PerfMark.format(2000, "search-run"),
            PerfMark.format(2300, "search-results", "5"),
            PerfMark.format(3000, "skip-request"),
            PerfMark.format(3400, "audio-playing"),
        ).joinToString("\n", transform = ::logLine) + "\n"

        assertEquals(0, runParser(healthy).first, "healthy marks must pass")
        assertEquals(
            2,
            runParser("$healthy\nE/AndroidRuntime( 4242): FATAL EXCEPTION: main\n").first,
            "a crash must fail the lab",
        )
        assertEquals(
            2,
            runParser("$healthy\nE/ActivityManager( 4242): ANR in com.tsf.music\n").first,
            "an ANR must fail the lab",
        )
        val hardLatency = listOf(
            PerfMark.format(1000, "play-request"),
            PerfMark.format(10_000, "audio-playing"),
            PerfMark.format(11_000, "skip-request"),
            PerfMark.format(11_500, "audio-playing"),
            PerfMark.format(12_000, "search-run"),
            PerfMark.format(12_300, "search-results", "5"),
        ).joinToString("\n", transform = ::logLine) + "\n"
        assertEquals(2, runParser(hardLatency).first, "a hard-ceiling latency breach must fail the lab")
        assertEquals(3, runParser("I/TSF-PERF( 4242): no marks here\n").first, "missing marks exit 3")
    }

    @DisplayName("F32: the app emits parser-compatible [TSF-PERF] marks on real cold-start/play/skip/search paths")
    @Test
    fun appEmitsPerfMarkersOnRealPaths() {
        val main = appDir.resolve("src/main/kotlin/com/tsf/music")
        val mainActivity = File(main, "MainActivity.kt").readText()
        assertTrue(mainActivity.contains("PerfMark.event(\"cold-start\""), "cold-start marker")
        val service = File(main, "TsfPlaybackService.kt").readText()
        assertTrue(service.contains("PerfMark.event(\"audio-playing\")"), "audio-playing marker")
        val sources = File(main, "AppSources.kt").readText()
        assertTrue(sources.contains("PerfMark.event(\"search-run\")"), "search-run marker")
        assertTrue(sources.contains("PerfMark.event(\"search-results\""), "search-results marker")
        val container = File(main, "TsfContainer.kt").readText()
        assertTrue(container.contains("perfMark = { event -> PerfMark.event(event) }"), "controller perf hook wiring")
        val controller = File(
            repoRoot,
            "native/core/audio/src/main/kotlin/com/tsf/music/core/audio/PlayerControllerCore.kt",
        ).readText()
        assertTrue(controller.contains("deps.perfMark(\"play-request\")"), "play request mark")
        assertTrue(controller.contains("deps.perfMark(\"skip-request\")"), "skip request mark")
        assertTrue(
            Regex("^\\[TSF-PERF] t=\\d+ event=[a-z-]+$").matches(PerfMark.format(1234, "audio-playing")),
            "PerfMark format must stay parser-compatible",
        )
    }
}
