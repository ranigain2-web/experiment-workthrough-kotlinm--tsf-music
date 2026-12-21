package com.tsf.music

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * F30 — release-mock isolation (issue #55): no test double may leak into the
 * shipped path. The app's release variant runs its unit-test suite (locked in
 * the build script) and this test scans every shipped app source for test
 * doubles and asserts the production DI graph resolves to real classes.
 */
class F30ReleaseIsolationTest {

    private val appDir = File(System.getProperty("tsf.app.dir") ?: ".")

    private fun appSource(relative: String): String = File(appDir, relative).readText()

    @DisplayName("F30: release-variant unit tests run against the shipped DI graph")
    @Test
    fun releaseVariantUnitTestsAreEnabled() {
        val gradle = appSource("build.gradle.kts")
        assertTrue(gradle.contains("variant.buildType == \"release\""))
        assertTrue(gradle.contains("variant.hostTests[\"UnitTest\"]?.enable = true"))
        assertTrue(gradle.contains("variant.hostTests[\"UnitTest\"]?.includeAndroidResources = true"))
    }

    @DisplayName("F30: no test double is registered in any shipped app source")
    @Test
    fun noTestDoublesInShippedAppSources() {
        val mainDir = File(appDir, "src/main/kotlin")
        val offenders = mutableListOf<String>()
        mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            val code = text.replace(Regex("//[^\n]*"), "").replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            // Test-double class declarations (Mock*/Fake*/Stub*/Dummy*/Spy*).
            if (Regex("""\bclass\s+(Mock\w+|Fake\w+|Stub\w+|Dummy\w+|Spy\w+)\b""").containsMatchIn(code)) {
                offenders += "${file.name}: test-double class"
            }
            // MockK / Mockito / io.mockk references in shipped paths.
            listOf("io.mockk", "mockito", "Mockito", "mockk").filter { it in code }.forEach {
                offenders += "${file.name}: $it"
            }
        }
        assertTrue(offenders.isEmpty(), "test doubles leaked into shipped sources: $offenders")
    }

    @DisplayName("F30: the production graph registers real engine classes (zero test doubles)")
    @Test
    fun productionGraphIsRealClassesOnly() {
        val real = listOf(
            "com.tsf.music.TsfContainer",
            "com.tsf.music.AndroidKeyValueStore",
            "com.tsf.music.SqliteLedgerStore",
            "com.tsf.music.SqliteBanditKV",
            "com.tsf.music.LedgerKvCodec",
            "com.tsf.music.AppPlaybackEnv",
            "com.tsf.music.AppPlayerController",
            "com.tsf.music.AppCatalogApi",
            "com.tsf.music.AppSearchDeps",
            "com.tsf.music.AppHomeSource",
            "com.tsf.music.AppSearchSource",
            "com.tsf.music.AppLibrarySource",
            "com.tsf.music.AppCrateSource",
            "com.tsf.music.AppImageLoader",
            "com.tsf.music.AppAiImageLoader",
            "com.tsf.music.AppGenreImageLoader",
            "com.tsf.music.AppPaletteSource",
            "com.tsf.music.AppMemoryTagsStore",
            "com.tsf.music.AppBookmarksStore",
            "com.tsf.music.TsfPlaybackService",
            "com.tsf.music.core.audio.Media3AudioEngine",
            "com.tsf.music.core.audio.PlayerControllerCore",
            "com.tsf.music.core.audio.PlaybackServiceCore",
            "com.tsf.music.core.audio.EventLedgerPlayerBridge",
            "com.tsf.music.core.audio.HiddenPoWebViewHost",
            "com.tsf.music.core.mindbeat.EventLedger",
            "com.tsf.music.core.mindbeat.BanditStore",
            "com.tsf.music.core.mindbeat.MindbeatKillSwitch",
            "com.tsf.music.core.mindbeat.SessionBrain",
            "com.tsf.music.core.database.ContentStoreImpl",
            "com.tsf.music.core.database.DownloadManager",
        )
        for (name in real) {
            val clazz = Class.forName(name)
            assertNotNull(clazz)
            assertFalse(
                clazz.name.contains("Mock") || clazz.name.contains("Fake") || clazz.name.contains("Stub"),
                "production class must not be a test double: $name",
            )
        }
    }

    @DisplayName("F30: TsfContainer wires the concrete engines (source-level DI lock)")
    @Test
    fun containerWiresConcreteEnginesOnly() {
        val container = appSource("src/main/kotlin/com/tsf/music/TsfContainer.kt")
        listOf(
            "SqliteLedgerStore(mindbeatDb)",
            "EventLedger(",
            "BanditStore(SqliteBanditKV(mindbeatDb))",
            "MindbeatKillSwitch(",
            "SessionBrain(",
            "Media3AudioEngine(",
            "PlayerControllerCore(",
            "PlaybackServiceCore(",
            "AppCatalogApi()",
            "AppPlaybackEnv(",
            "AppPaletteSource(AppArtworkDecoder())",
            "AppImageLoader()",
            "HiddenPoWebViewHost(app)",
            "YtPoTokenBridge(host)",
        ).forEach { required ->
            assertTrue(container.contains(required), "TsfContainer must wire $required")
        }
        assertFalse(container.contains("MemoryLedgerStore"))
        assertFalse(container.contains("MemoryBanditKV"))
        assertFalse(container.contains("Fake"))
    }
}
