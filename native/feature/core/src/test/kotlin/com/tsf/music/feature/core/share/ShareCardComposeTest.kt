package com.tsf.music.feature.core.share

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.feature.core.PulseComposeBase
import com.tsf.music.feature.core.components.ProvidePulseImageLoader
import com.tsf.music.feature.core.components.PulseImageLoader
import com.tsf.music.feature.core.fixtureTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33], qualifiers = "w600dp-h900dp")
class ShareCardComposeTest : PulseComposeBase() {

    private fun textLayout(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    @Test
    fun F24_shareCardVisualSpecSizeBorderAndTypography() {
        val track = fixtureTrack("sc", title = "  Kesariya  ", artist = " Arijit Singh ", artwork = "https://art/sc.jpg")
        setPulseContent {
            ShareCard(active = track, lyricLine = "[00:12.34] Teri Aankhon Mein")
        }
        settle()

        val card = compose.onNodeWithTag("share-card").getUnclippedBoundsInRoot()
        assertEquals(540f, (card.right - card.left).value, 0.5f)
        assertEquals(540f, (card.bottom - card.top).value, 0.5f)

        // masthead + 3dp border + 24dp padding (border-box content inset 27)
        compose.onNodeWithTag("share-card-brand", useUnmergedTree = true).assertTextEquals("TSF MUSIC")
        val brandBounds = compose.onNodeWithTag("share-card-brand", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()
        assertEquals(card.left.value + 27f + 18f + 10f, brandBounds.left.value, 1.0f)

        val brand = textLayout("share-card-brand").layoutInput.style
        assertEquals(17f, brand.fontSize.value, 0.01f)
        assertEquals(2.4f, brand.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink, brand.color)
        assertEquals(FontWeight.Bold, brand.fontWeight)

        compose.onNodeWithTag("share-card-state", useUnmergedTree = true).assertTextEquals("NOW PLAYING")
        val state = textLayout("share-card-state").layoutInput.style
        assertEquals(11f, state.fontSize.value, 0.01f)
        assertEquals(1.6f, state.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, state.color)

        // lyric strip — raw LRC stamp sanitized before printing
        compose.onNodeWithTag("share-card-lyric-kicker", useUnmergedTree = true)
            .assertTextEquals("THE LINE RIGHT NOW")
        val kicker = textLayout("share-card-lyric-kicker").layoutInput.style
        assertEquals(10f, kicker.fontSize.value, 0.01f)
        assertEquals(2f, kicker.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.orangeDeep, kicker.color)
        compose.onNodeWithTag("share-card-lyric", useUnmergedTree = true)
            .assertTextEquals("Teri Aankhon Mein")
        val lyricLayout = textLayout("share-card-lyric")
        assertEquals(20f, lyricLayout.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(26f, lyricLayout.layoutInput.style.lineHeight.value, 0.01f)
        assertEquals(PulseFonts.display, lyricLayout.layoutInput.style.fontFamily)
        assertEquals(2, lyricLayout.layoutInput.maxLines)

        // title block — trimmed text, fitted display type + riding lineHeight
        compose.onNodeWithTag("share-card-title", useUnmergedTree = true).assertTextEquals("Kesariya")
        val titleLayout = textLayout("share-card-title")
        assertEquals(44f, titleLayout.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(48f, titleLayout.layoutInput.style.lineHeight.value, 0.01f)
        assertEquals(PulseFonts.display, titleLayout.layoutInput.style.fontFamily)
        assertEquals(PulseColors.ink, titleLayout.layoutInput.style.color)
        assertEquals(2, titleLayout.layoutInput.maxLines)

        compose.onNodeWithTag("share-card-artist", useUnmergedTree = true).assertTextEquals("Arijit Singh")
        val artistLayout = textLayout("share-card-artist")
        assertEquals(15f, artistLayout.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(1.2f, artistLayout.layoutInput.style.letterSpacing.value, 0.01f)
        assertEquals(PulseFonts.spaceMono, artistLayout.layoutInput.style.fontFamily)
        assertEquals(PulseColors.ink60, artistLayout.layoutInput.style.color)
        assertEquals(1, artistLayout.layoutInput.maxLines)

        compose.onNodeWithTag("share-card-foot", useUnmergedTree = true)
            .assertTextEquals("SHARED FROM TSF MUSIC")
        val foot = textLayout("share-card-foot").layoutInput.style
        assertEquals(10f, foot.fontSize.value, 0.01f)
        assertEquals(2f, foot.letterSpacing.value, 0.01f)
        assertEquals(PulseColors.ink40, foot.color)

        // No loader → honest ♪ placeholder in the artwork window.
        compose.onNodeWithTag("share-card-art-empty", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_shareCardLongTitleStepsDownAndInstrumentalHidesLyricStrip() {
        val track = fixtureTrack("long", title = "x".repeat(45), artist = "Artist", artwork = "")
        setPulseContent {
            ShareCard(active = track, lyricLine = "[instrumental]")
        }
        settle()

        compose.onNodeWithTag("share-card-title", useUnmergedTree = true)
            .assertTextEquals("x".repeat(45))
        val titleLayout = textLayout("share-card-title")
        assertEquals(24f, titleLayout.layoutInput.style.fontSize.value, 0.01f)
        assertEquals(28f, titleLayout.layoutInput.style.lineHeight.value, 0.01f)

        compose.onNodeWithTag("share-card-lyric", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("share-card-lyric-kicker", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("share-card-art-empty", useUnmergedTree = true).assertExists()
    }

    @Test
    fun F24_shareCardArtworkSettleReportedThroughLoader() {
        val track = fixtureTrack("loader", title = "Artwork Song", artist = "Artist", artwork = "https://art/loader.jpg")
        val rendered = mutableListOf<String>()
        val settled = mutableListOf<Boolean>()
        val loader = object : PulseImageLoader {
            @androidx.compose.runtime.Composable
            override fun Render(uri: String, contentDescription: String?, modifier: Modifier) {
                Box(modifier.fillMaxSize().testTag("unexpected-render"))
            }

            @androidx.compose.runtime.Composable
            override fun RenderSettled(
                uri: String,
                contentDescription: String?,
                modifier: Modifier,
                onSettled: (Boolean) -> Unit,
            ) {
                rendered += uri
                Box(modifier.fillMaxSize().testTag("settled-art"))
                LaunchedEffect(uri) { onSettled(true) }
            }
        }
        setPulseContent {
            ProvidePulseImageLoader(loader) {
                ShareCard(
                    active = track,
                    lyricLine = null,
                    onArtworkSettled = { settled += it },
                )
            }
        }
        settle()
        assertEquals(listOf("https://art/loader.jpg"), rendered)
        assertEquals(listOf(true), settled)
        compose.onNodeWithTag("settled-art", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("unexpected-render", useUnmergedTree = true).assertDoesNotExist()
        assertFalse(settled.isEmpty())
        assertTrue(settled.single())
    }
}
