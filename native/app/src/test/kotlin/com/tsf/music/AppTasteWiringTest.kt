package com.tsf.music

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.emptyProfile
import com.tsf.music.core.network.FetchFn
import com.tsf.music.core.network.FetchResponse
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.core.network.clearArtistCachesForTests
import com.tsf.music.core.network.resetSaavnMemosForTests
import com.tsf.music.feature.ai.DnaArtist
import com.tsf.music.feature.ai.TasteDna
import com.tsf.music.feature.ai.encodeTasteDna
import com.tsf.music.feature.core.components.ToastController
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Issues #96 / #97 — production wiring regressions for the shipped Taste
 * surface:
 * - blend creation resolves live catalog tracks, persists the playlist and
 *   clears the pasted code only on persisted success;
 * - Data saver and recommendations toggles are Compose-reactive, persist,
 *   surface switch semantics and never navigate or mutate the profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class AppTasteWiringTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(ComposeHostRule()).around(compose)

    // DES-ECB("38346591") of https://cdn.example.com/song_96.mp4
    private val encryptedUrl = "ID2ieOjCrwdZ1xQ7dJUnHIRTnJ7wtrF84nWBwalU1hKD8xWi/2ivew=="

    private val seedTs = 1_780_000_000_000L

    private fun row(id: String, title: String, artist: String): String =
        """{"id":"$id","title":"$title","image":"https://cdn/150x150.jpg",""" +
            """"encrypted_media_url":"$encryptedUrl","duration":"200",""" +
            """"more_info":{"artistMap":{"primary_artists":[{"name":"$artist","id":"artist-$id"}]}}}"""

    private fun catalogBody(): String = """
        {"results":[
            ${row("ar1", "Arijit Song 1", "Arijit Singh")},
            ${row("ar2", "Arijit Song 2", "Arijit Singh")},
            ${row("ar3", "Arijit Song 3", "Arijit Singh")},
            ${row("pr1", "Pritam Song 1", "Pritam")},
            ${row("pr2", "Pritam Song 2", "Pritam")},
            ${row("pr3", "Pritam Song 3", "Pritam")},
            ${row("du1", "Dua Song 1", "Dua Lipa")},
            ${row("du2", "Dua Song 2", "Dua Lipa")},
            ${row("du3", "Dua Song 3", "Dua Lipa")},
            ${row("co1", "Coldplay Song 1", "Coldplay")},
            ${row("co2", "Coldplay Song 2", "Coldplay")},
            ${row("co3", "Coldplay Song 3", "Coldplay")}
        ]}
    """.trimIndent()

    @Before
    fun setUp() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    @After
    fun tearDown() {
        TsfContainer.resetForTests()
        NetworkRuntime.resetForTests()
        clearArtistCachesForTests()
        resetSaavnMemosForTests()
    }

    private fun boot(): TsfContainer.Runtime =
        TsfContainer.init(RuntimeEnvironment.getApplication())

    private fun seededProfile() = emptyProfile(seedTs).apply {
        sessionCount = 4
        artists["arijit singh"] = AffinityEntry(4.2, seedTs, 9)
        artists["pritam"] = AffinityEntry(2.0, seedTs, 4)
        artists["dua lipa"] = AffinityEntry(1.1, seedTs, 2)
    }

    private fun friendCode(): String = encodeTasteDna(
        TasteDna(
            v = 1,
            artists = listOf(
                DnaArtist("Arijit Singh", 3.8),
                DnaArtist("Coldplay", 1.0),
                DnaArtist("Pritam", 2.2),
            ),
            genres = listOf(DnaArtist("bollywood", 3.0)),
            energy = 0.4,
            valence = 0.6,
            at = seedTs,
        )
    )

    private fun inputText(): String =
        compose.onNodeWithTag("taste-blend-input")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun switchState(tag: String): ToggleableState =
        compose.onNodeWithTag("$tag-switch", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.ToggleableState]

    private fun freshProfile(runtime: TsfContainer.Runtime) = emptyProfile(runtime.now()).apply {
        val now = runtime.now()
        sessionCount = 4
        artists["arijit singh"] = AffinityEntry(4.2, now, 9)
        artists["pritam"] = AffinityEntry(2.0, now, 4)
        artists["dua lipa"] = AffinityEntry(1.1, now, 2)
    }

    @Test
    fun boostMuteUnmutePersistWithExactTsToastsAndNormalizedKeys() {
        val runtime = boot()
        runtime.profile.value = freshProfile(runtime)
        val toast = ToastController()
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = {}) } }

        compose.onNodeWithTag("taste-boost-arijit singh").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            toast.current?.message == "Arijit Singh boosted" &&
                runtime.profile.value.corrections.boosts["arijit singh"] == 2.0
        }
        compose.waitForIdle()
        assertTrue(runtime.profile.value.corrections.mutedArtists.isEmpty())

        compose.onNodeWithTag("taste-mute-arijit singh").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            toast.current?.message == "Arijit Singh muted" &&
                "arijit singh" in runtime.profile.value.corrections.mutedArtists
        }
        compose.waitForIdle()
        assertEquals(
            "mute preserves the existing boost",
            2.0,
            runtime.profile.value.corrections.boosts["arijit singh"] ?: Double.NaN,
            0.0,
        )

        compose.onNodeWithTag("taste-mute-arijit singh").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            toast.current?.message == "Arijit Singh un-muted" &&
                runtime.profile.value.corrections.mutedArtists.isEmpty()
        }
        compose.waitForIdle()
        assertEquals(
            "un-mute leaves boosts untouched",
            2.0,
            runtime.profile.value.corrections.boosts["arijit singh"] ?: Double.NaN,
            0.0,
        )

        val persisted = runBlocking {
            runtime.ledgerStore.getKV<com.tsf.music.core.mindbeat.Corrections>(
                com.tsf.music.core.mindbeat.TrustKeys.CORRECTIONS,
            )
        }!!
        assertTrue(persisted.mutedArtists.isEmpty())
        assertEquals(2.0, persisted.boosts["arijit singh"] ?: Double.NaN, 0.0)
        assertFalse("raw display key is never stored", persisted.boosts.containsKey("Arijit Singh"))
    }

    @Test
    fun shareDnaHandsCompleteCodeAndTitleToShareHostNotToast() {
        val runtime = boot()
        runtime.profile.value = freshProfile(runtime)
        val toast = ToastController()
        val host = RecordingShareHost()
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = {}, shareHost = host) } }

        compose.onNodeWithTag("taste-share-dna").performScrollTo().performClick()
        compose.waitUntil(10_000) { host.titledTexts.isNotEmpty() }
        compose.waitForIdle()

        val (code, title) = host.titledTexts.single()
        assertEquals("My Taste DNA \u00B7 TSF Music", title)
        assertTrue("complete base64url DNA payload (>150 chars), was ${code.length}", code.length > 150)
        assertTrue(code.startsWith("eyJ2Ijox"))
        assertTrue(
            "the transient toast must never carry the raw DNA code",
            toast.current?.message?.contains(code) != true,
        )
    }

    @Test
    fun shareDnaTooYoungShowsExactTsCopyAndNeverOpensShareHost() {
        val runtime = boot()
        runtime.profile.value = emptyProfile(runtime.now())
        val toast = ToastController()
        val host = RecordingShareHost()
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = {}, shareHost = host) } }

        compose.onNodeWithTag("taste-share-dna").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            toast.current?.message == "YOUR DNA IS TOO YOUNG TO SHARE \u2014 LISTEN A LITTLE FIRST"
        }
        compose.waitForIdle()

        assertTrue(host.titledTexts.isEmpty())
        assertTrue(host.texts.isEmpty())
    }

    @Test
    fun blendCreatePersistsResolvedPlaylistClearsInputAndReportsCount() {
        val runtime = boot()
        runtime.profile.value = seededProfile()
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> FetchResponse(200, catalogBody()) }
        val toast = ToastController()
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = {}) } }

        compose.onNodeWithTag("taste-blend-input").performTextInput(friendCode())
        compose.onNodeWithTag("taste-create-blend").performScrollTo().performClick()

        compose.waitUntil(10_000) {
            runtime.store.getPlaylists().isNotEmpty() &&
                toast.current?.message?.startsWith("BLEND CREATED") == true
        }
        compose.waitForIdle()

        val playlists = runtime.store.getPlaylists()
        assertEquals(1, playlists.size)
        val blend = playlists.single()
        assertTrue(
            "blend playlist carries the TS name prefix: ${blend.name}",
            blend.name.startsWith("Taste DNA Blend · "),
        )
        val expectedTitles = listOf(
            "Arijit Song 1", "Arijit Song 2", "Arijit Song 3",
            "Pritam Song 1", "Pritam Song 2", "Pritam Song 3",
            "Dua Song 1", "Dua Song 2", "Dua Song 3",
            "Coldplay Song 1", "Coldplay Song 2", "Coldplay Song 3",
        )
        assertEquals(expectedTitles, blend.tracks.map { it.title })
        assertEquals(12, blend.tracks.size)
        assertTrue("resolved tracks keep real provider ids", blend.tracks.all { it.id.startsWith("saavn-") })

        val message = toast.current?.message
        assertEquals("BLEND CREATED · 12 SONGS · 2 SHARED", message)
        assertTrue(
            "toast count equals the persisted track count",
            message!!.contains("· ${blend.tracks.size} SONGS ·"),
        )
        assertEquals("persisted success clears the pasted code", "", inputText())
    }

    @Test
    fun blendResolutionFailureKeepsPastedCodeAndCreatesNoPlaylist() {
        val runtime = boot()
        runtime.profile.value = seededProfile()
        val failures = mutableListOf<String>()
        NetworkRuntime.onBestEffortFailure = { stage, _ -> failures += stage }
        NetworkRuntime.fetchImpl = FetchFn { _, _, _ -> throw IOException("taste blend offline lab") }
        val toast = ToastController()
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = {}) } }

        val code = friendCode()
        compose.onNodeWithTag("taste-blend-input").performTextInput(code)
        compose.onNodeWithTag("taste-create-blend").performScrollTo().performClick()

        compose.waitUntil(10_000) { toast.current != null }
        compose.waitForIdle()

        assertTrue(runtime.store.getPlaylists().isEmpty())
        assertEquals("NOTHING RESOLVED — CHECK YOUR CONNECTION AND RETRY", toast.current?.message)
        assertEquals("failure never clears the pasted code", code, inputText())
        assertEquals(
            "each catalog lookup failure is reported, never silently swallowed",
            listOf("taste.blend.artistTracks", "taste.blend.artistTracks", "taste.blend.artistTracks", "taste.blend.artistTracks"),
            failures,
        )
        compose.onNodeWithText("CREATE BLEND PLAYLIST", ignoreCase = true).assertExists()
    }

    @Test
    fun dataSaverTogglePersistsUpdatesCopyAndSwitchSemantics() {
        val runtime = boot()
        runtime.profile.value = seededProfile()
        runtime.store.setDataSaver(false)
        NetworkRuntime.dataSaverActive = false
        val toast = ToastController()
        var backCalls = 0
        val profileBefore = runtime.profile.value
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = { backCalls += 1 }) } }

        assertEquals(ToggleableState.Off, switchState("taste-data-saver"))
        compose.onNodeWithText(
            "Streaming at full 320 kbps. Turn on to use about a third of the data.",
            ignoreCase = true,
        ).assertExists()

        compose.onNodeWithTag("taste-data-saver").performScrollTo().performClick()
        compose.waitUntil(5_000) { runtime.store.getDataSaver() }
        compose.waitForIdle()

        assertTrue(runtime.store.getDataSaver())
        assertTrue(NetworkRuntime.dataSaverActive)
        assertEquals(ToggleableState.On, switchState("taste-data-saver"))
        compose.onNodeWithText(
            "Streaming at the catalog's native 96/160 kbps. Your mobile data says thanks.",
            ignoreCase = true,
        ).assertExists()
        assertEquals("DATA SAVER ON", toast.current?.message)
        assertEquals("toggle never navigates", 0, backCalls)
        assertEquals("toggle never mutates the external profile", profileBefore, runtime.profile.value)
    }

    @Test
    fun recommendationsToggleFlipsBrainUpdatesSwitchAndNeverNavigatesOrMutatesProfile() {
        val runtime = boot()
        runtime.profile.value = seededProfile()
        runtime.brainDisabled = false
        val toast = ToastController()
        var backCalls = 0
        val profileBefore = runtime.profile.value
        compose.setContent { PulseTheme { TsfTasteScreen(runtime, toast, onBack = { backCalls += 1 }) } }

        assertEquals(ToggleableState.Off, switchState("taste-disable-recs"))
        compose.onNodeWithTag("taste-disable-recs").performScrollTo().performClick()
        compose.waitUntil(5_000) { runtime.brainDisabled }
        compose.waitForIdle()

        assertTrue(runtime.brainDisabled)
        assertEquals(ToggleableState.On, switchState("taste-disable-recs"))
        assertEquals("RECOMMENDATIONS OFF", toast.current?.message)
        assertEquals("toggle never navigates", 0, backCalls)
        assertEquals("toggle never mutates the external profile", profileBefore, runtime.profile.value)

        compose.onNodeWithTag("taste-disable-recs").performClick()
        compose.waitUntil(5_000) { !runtime.brainDisabled }
        compose.waitForIdle()

        assertFalse(runtime.brainDisabled)
        assertEquals(ToggleableState.Off, switchState("taste-disable-recs"))
        assertEquals("RECOMMENDATIONS ON", toast.current?.message)
        assertFalse(runBlocking { runtime.killSwitch.isDisabled() })
        assertEquals("toggle never navigates", 0, backCalls)
        assertEquals("toggle never mutates the external profile", profileBefore, runtime.profile.value)
    }
}
