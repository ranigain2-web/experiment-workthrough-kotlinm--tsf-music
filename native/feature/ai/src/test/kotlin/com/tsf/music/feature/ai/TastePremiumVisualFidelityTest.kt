package com.tsf.music.feature.ai

/**
 * Pixel/geometry locks for the PULSE brutalist chrome on Taste + Premium
 * (handoff §16 known visual gaps). Robolectric native graphics lets us
 * assert the actual border/fill colors instead of merely checking that a
 * node exists.
 */

import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseTheme
import com.tsf.music.core.mindbeat.AffinityEntry
import com.tsf.music.core.mindbeat.emptyProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TastePremiumVisualFidelityTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val density: Float
        get() = compose.activity.resources.displayMetrics.density

    private fun profile() = emptyProfile(1_780_000_000_000L).apply {
        sessionCount = 4
        artists["arijit singh"] = AffinityEntry(4.2, 1_780_000_000_000L, 9)
        artists["pritam"] = AffinityEntry(2.0, 1_780_000_000_000L, 4)
        genres["bollywood"] = AffinityEntry(3.0, 1_780_000_000L, 8)
    }

    private fun noopActions() = TasteActions(
        onBack = {},
        onShareDna = {},
        onCreateBlend = {},
        onExport = {},
        onToggleRecommendations = {},
        onToggleDataSaver = {},
        onBoostArtist = {},
        onMuteArtist = { _, _ -> },
        onReset = {},
    )

    private fun assertColorNear(label: String, expected: Color, actual: Color, tolerance: Float = 0.03f) {
        val delta = max(
            max(abs(expected.red - actual.red), abs(expected.green - actual.green)),
            max(abs(expected.blue - actual.blue), abs(expected.alpha - actual.alpha)),
        )
        assertTrue("$label: expected $expected but was $actual (delta=$delta)", delta <= tolerance)
    }

    @Test
    fun tasteTopBarHasInkBottomRuleAndCenteredUppercaseDisplayLabel() {
        compose.setContent { PulseTheme { TasteScreen(profile(), noopActions()) } }

        compose.onNodeWithText("TASTE DNA").assertExists()
        val root = compose.onNodeWithTag("ai-responsive").fetchSemanticsNode().boundsInRoot
        val bar = compose.onNodeWithTag("taste-top-bar").fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag("taste-top-label").fetchSemanticsNode().boundsInRoot

        assertTrue(
            "top bar spans the window: bar=${bar.width} root=${root.width}",
            abs(bar.width - root.width) <= 2f,
        )
        val labelCentre = (label.left + label.right) / 2f
        val barCentre = (bar.left + bar.right) / 2f
        assertTrue(
            "top label sits centred: label=$labelCentre bar=$barCentre",
            abs(labelCentre - barCentre) <= 2f,
        )

        val img = compose.onNodeWithTag("taste-top-bar").captureToImage()
        val px = img.toPixelMap()
        val midX = img.width / 2
        assertColorNear("bottom 2dp rule (edge)", PulseColors.ink, px[midX, img.height - 1])
        val inRule = img.height - max(1, (density * 1.5f).toInt())
        assertColorNear("bottom 2dp rule (second dp)", PulseColors.ink, px[midX, inRule])
        assertColorNear("bar fill above rule", PulseColors.paper, px[(density * 4f).toInt(), img.height / 2])
    }

    @Test
    fun tasteWeightBarUsesAcidFillOnBorderedPaper2Track() {
        compose.setContent { PulseTheme { TasteScreen(profile(), noopActions()) } }

        val img = compose.onNodeWithTag("taste-weight-pritam").captureToImage()
        val px = img.toPixelMap()
        val midY = img.height / 2
        assertEquals("weight track is 8dp tall", 8f * density, img.height.toFloat(), 1.5f)
        assertColorNear("weight track left border", PulseColors.ink, px[0, midY])
        assertColorNear("weight fill is acid", PulseColors.acid, px[(img.width * 0.2f).toInt(), midY])
        assertColorNear("empty track is paper2", PulseColors.paper2, px[(img.width * 0.78f).toInt(), midY])
    }

    @Test
    fun tasteExplorationBarUsesOrangeOnPaper2WithInkBorder() {
        val p = profile().apply { exploration.epsilon = 0.25 }
        compose.setContent { PulseTheme { TasteScreen(p, noopActions()) } }

        val img = compose.onNodeWithTag("taste-exploration-bar").captureToImage()
        val px = img.toPixelMap()
        val midY = img.height / 2
        assertEquals("exploration bar is 10dp tall", 10f * density, img.height.toFloat(), 1.5f)
        assertColorNear("exploration border", PulseColors.ink, px[0, midY])
        assertColorNear("exploration fill is orange", PulseColors.orange, px[(img.width * 0.1f).toInt(), midY])
        assertColorNear("exploration track is paper2", PulseColors.paper2, px[(img.width * 0.8f).toInt(), midY])
    }

    @Test
    fun tasteBlendButtonsUseTsFillsAndInkBorders() {
        compose.setContent { PulseTheme { TasteScreen(profile(), noopActions()) } }

        val share = compose.onNodeWithTag("taste-share-dna").captureToImage()
        val sharePx = share.toPixelMap()
        assertColorNear("share left border", PulseColors.ink, sharePx[0, share.height / 2])
        assertColorNear(
            "share fill is orangeDeep",
            PulseColors.orangeDeep,
            sharePx[share.width / 2, share.height - (density * 4f).toInt()],
        )

        val create = compose.onNodeWithTag("taste-create-blend").captureToImage()
        val createPx = create.toPixelMap()
        assertColorNear("create left border", PulseColors.ink, createPx[0, create.height / 2])
        assertColorNear(
            "create fill is acid",
            PulseColors.acid,
            createPx[create.width / 2, create.height - (density * 4f).toInt()],
        )
    }

    @Test
    fun tasteSwitchesMatchTsTrackAndThumbChrome() {
        compose.setContent {
            PulseTheme {
                TasteScreen(profile(), noopActions(), dataSaver = true)
            }
        }

        compose.onNodeWithTag("taste-disable-recs").performScrollTo()
        compose.waitForIdle()
        val off = compose
            .onNodeWithTag("taste-disable-recs-switch", useUnmergedTree = true)
            .captureToImage()
        val offPx = off.toPixelMap()
        assertEquals("switch is 40dp wide", 40f * density, off.width.toFloat(), 1.5f)
        assertEquals("switch is 22dp tall", 22f * density, off.height.toFloat(), 1.5f)
        val offMidY = off.height / 2
        assertColorNear("off border ink", PulseColors.ink, offPx[0, offMidY])
        assertColorNear(
            "off thumb stays pinned right as ink",
            PulseColors.ink,
            offPx[off.width - (density * 8f).toInt(), offMidY],
        )
        assertColorNear(
            "off interior is paper2",
            PulseColors.paper2,
            offPx[(density * 7f).toInt(), offMidY],
        )

        compose.onNodeWithTag("taste-data-saver").performScrollTo()
        compose.waitForIdle()
        val on = compose
            .onNodeWithTag("taste-data-saver-switch", useUnmergedTree = true)
            .captureToImage()
        val onPx = on.toPixelMap()
        val onMidY = on.height / 2
        assertColorNear("on border ink", PulseColors.ink, onPx[0, onMidY])
        assertColorNear(
            "on track is acid",
            PulseColors.acid,
            onPx[(density * 7f).toInt(), onMidY],
        )
        assertColorNear(
            "on thumb is accentBright (not ink)",
            PulseColors.accentBright,
            onPx[on.width - (density * 8f).toInt(), onMidY],
        )
    }

    @Test
    fun premiumBackButtonAndHeroCarryInkChrome() {
        compose.setContent {
            PulseTheme {
                PremiumScreen(onBack = {}, onGetPremium = {}, onSeeYourSound = {})
            }
        }

        val back = compose.onNodeWithTag("premium-back").captureToImage()
        val backPx = back.toPixelMap()
        assertColorNear("back border is ink", PulseColors.ink, backPx[0, back.height / 2])
        assertColorNear("back fill is paper", PulseColors.paper, backPx[(density * 4f).toInt(), back.height / 2])

        val hero = compose.onNodeWithTag("premium-hero").captureToImage()
        val heroPx = hero.toPixelMap()
        val midX = hero.width / 2
        assertColorNear("hero bottom rule edge", PulseColors.ink, heroPx[midX, hero.height - 1])
        assertColorNear(
            "hero bottom 2dp rule",
            PulseColors.ink,
            heroPx[midX, hero.height - max(1, (density * 1.5f).toInt())],
        )
        assertColorNear("hero paper fill", PulseColors.paper, heroPx[(density * 4f).toInt(), hero.height / 2])
    }

    @Test
    fun premiumSectionRuleFeatureChecksAndCtaMatchTs() {
        compose.setContent {
            PulseTheme {
                PremiumScreen(onBack = {}, onGetPremium = {}, onSeeYourSound = {})
            }
        }

        val rule = compose.onNodeWithTag("premium-sec-rule").captureToImage()
        val rulePx = rule.toPixelMap()
        assertEquals("section rule is 2dp", 2f * density, rule.height.toFloat(), 1.5f)
        assertColorNear("section rule ink", PulseColors.ink, rulePx[rule.width / 2, rule.height / 2])

        val check = compose.onNodeWithTag("premium-check-0").captureToImage()
        val checkPx = check.toPixelMap()
        assertEquals("check box is 20dp", 20f * density, check.height.toFloat(), 1.5f)
        assertColorNear("check box border", PulseColors.ink, checkPx[0, check.height / 2])
        assertColorNear(
            "check box acid fill",
            PulseColors.acid,
            checkPx[(density * 3f).toInt(), (density * 3f).toInt()],
        )

        val cta = compose.onNodeWithTag("premium-cta").captureToImage()
        val ctaPx = cta.toPixelMap()
        assertColorNear("cta ink fill", PulseColors.ink, ctaPx[cta.width / 2, cta.height - (density * 4f).toInt()])
        var hasAcidGlyph = false
        for (y in 0 until cta.height) {
            for (x in 0 until cta.width) {
                val c = ctaPx[x, y]
                if (abs(c.red - PulseColors.acid.red) <= 0.12f &&
                    abs(c.green - PulseColors.acid.green) <= 0.12f &&
                    abs(c.blue - PulseColors.acid.blue) <= 0.12f
                ) {
                    hasAcidGlyph = true
                    break
                }
            }
            if (hasAcidGlyph) break
        }
        assertTrue("GET PREMIUM text must render in acid on the ink CTA", hasAcidGlyph)
    }

    @Test
    fun premiumSoundButtonWrapsItsContentWithBorderedPaperChrome() {
        compose.setContent {
            PulseTheme {
                PremiumScreen(onBack = {}, onGetPremium = {}, onSeeYourSound = {})
            }
        }

        val root = compose.onNodeWithTag("ai-responsive").fetchSemanticsNode().boundsInRoot
        val sound = compose.onNodeWithTag("premium-sound").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "sound button should wrap its content, not span the body: width=${sound.width} root=${root.width}",
            sound.width < root.width * 0.9f,
        )

        val img = compose.onNodeWithTag("premium-sound").captureToImage()
        val px = img.toPixelMap()
        assertColorNear("sound border ink", PulseColors.ink, px[0, img.height / 2])
        assertColorNear(
            "sound paper fill",
            PulseColors.paper,
            px[img.width / 2, img.height - (density * 4f).toInt()],
        )
    }

    @Test
    fun premiumBodySpacingHeroCopyAndFinePrintMatchTsGeometry() {
        compose.setContent {
            PulseTheme {
                PremiumScreen(onBack = {}, onGetPremium = {}, onSeeYourSound = {})
            }
        }

        val copy = compose.onNodeWithTag("premium-copy").fetchSemanticsNode().boundsInRoot
        assertEquals(
            "hero copy is two 17dp lines (320dp max width)",
            34f * density,
            copy.height,
            2f,
        )

        val lastFeature = compose.onNodeWithTag("premium-feature-4")
            .performScrollTo().fetchSemanticsNode().boundsInRoot
        val cta = compose.onNodeWithTag("premium-cta").performScrollTo().fetchSemanticsNode().boundsInRoot
        assertEquals(
            "CTAs sit below the feature row's 6dp bottom padding + 12dp body gap + 14dp marginTop",
            32f * density,
            cta.top - lastFeature.bottom,
            2f,
        )

        val fine = compose.onNodeWithTag("premium-fine").performScrollTo().fetchSemanticsNode().boundsInRoot
        assertEquals(
            "fine print sits 12dp body gap + 2dp marginTop below the CTA",
            14f * density,
            fine.top - cta.bottom,
            2f,
        )
    }
}
