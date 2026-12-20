package com.tsf.music.feature.core.share

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tsf.music.core.designsystem.MonoText
import com.tsf.music.core.designsystem.PulseColors
import com.tsf.music.core.designsystem.PulseFonts
import com.tsf.music.core.designsystem.hardShadow
import com.tsf.music.core.model.Track
import com.tsf.music.feature.core.components.LocalPulseImageLoader

/**
 * The PULSE share artifact, mirroring `src/share/ShareCard.tsx`: an
 * off-screen 540×540 paper/ink card captured into a 1080px PNG for the
 * native share sheet. Mounted off the screen edge by PlayerScreen; never
 * focusable or hittable, invisible to the user, real to the capture layer.
 */
@Composable
fun ShareCard(
    active: Track?,
    lyricLine: String?,
    modifier: Modifier = Modifier,
    onArtworkSettled: ((Boolean) -> Unit)? = null,
) {
    val line = ShareCardSpec.sanitizeLyricLine(lyricLine)
    val title = active?.title?.trim().orEmpty()
    val artist = active?.artist?.trim().orEmpty()
    val titleSize = ShareCardSpec.fitTitleSize(title)
    val artwork = active?.artwork.orEmpty()

    Column(
        modifier = modifier
            .requiredSize(ShareCardSpec.CARD_SIZE_DP.dp)
            .hardShadow(ShareCardSpec.SHADOW_OFFSET_DP.dp, PulseColors.ink78)
            .background(PulseColors.paper)
            .border(ShareCardSpec.BORDER_WIDTH_DP.dp, PulseColors.ink)
            .testTag("share-card")
            // RN width/height include the 3dp border + 24dp padding
            // (border-box); Compose's border doesn't consume layout space.
            .padding((ShareCardSpec.BORDER_WIDTH_DP + ShareCardSpec.PADDING_DP).dp),
    ) {
        // masthead: brand mark + honest state
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(PulseColors.acid)
                        .border(2.dp, PulseColors.ink),
                )
                MonoText(
                    text = "TSF MUSIC",
                    modifier = Modifier.padding(start = 10.dp).testTag("share-card-brand"),
                    size = 17.sp,
                    color = PulseColors.ink,
                    bold = true,
                    letterSpacing = 2.4.sp,
                    maxLines = 1,
                )
            }
            MonoText(
                text = "NOW PLAYING",
                modifier = Modifier.testTag("share-card-state"),
                size = 11.sp,
                color = PulseColors.ink40,
                letterSpacing = 1.6.sp,
                maxLines = 1,
            )
        }

        // artwork owns the card — settle-reported so capture never ships a blank
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(PulseColors.paper2)
                .border(2.dp, PulseColors.ink)
                .testTag("share-card-artwork"),
            contentAlignment = Alignment.Center,
        ) {
            val loader = LocalPulseImageLoader.current
            if (artwork.isNotBlank() && loader != null) {
                loader.RenderSettled(
                    uri = artwork,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    onSettled = { ok -> onArtworkSettled?.invoke(ok) },
                )
            } else {
                Text(
                    text = "\u266A",
                    color = PulseColors.ink16,
                    fontFamily = PulseFonts.display,
                    fontSize = 64.sp,
                    modifier = Modifier.testTag("share-card-art-empty"),
                )
            }
        }

        // the edge: the exact synced moment, if we know it
        if (line != null) {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                MonoText(
                    text = "THE LINE RIGHT NOW",
                    modifier = Modifier.padding(bottom = 4.dp).testTag("share-card-lyric-kicker"),
                    size = 10.sp,
                    color = PulseColors.orangeDeep,
                    bold = true,
                    letterSpacing = 2.sp,
                    maxLines = 1,
                )
                Text(
                    text = line,
                    modifier = Modifier.testTag("share-card-lyric"),
                    color = PulseColors.ink,
                    fontFamily = PulseFonts.display,
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // title block — lineHeight rides the fitted size
        Text(
            text = title,
            modifier = Modifier.padding(top = 12.dp).testTag("share-card-title"),
            color = PulseColors.ink,
            fontFamily = PulseFonts.display,
            fontSize = titleSize.sp,
            lineHeight = (titleSize + 4).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = artist,
            modifier = Modifier.padding(top = 6.dp).testTag("share-card-artist"),
            color = PulseColors.ink60,
            fontFamily = PulseFonts.spaceMono,
            fontWeight = FontWeight.W400,
            fontSize = 15.sp,
            letterSpacing = 1.2.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        // foot rule + provenance
        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(PulseColors.ink),
        )
        MonoText(
            text = "SHARED FROM TSF MUSIC",
            modifier = Modifier.padding(top = 8.dp).testTag("share-card-foot"),
            size = 10.sp,
            color = PulseColors.ink40,
            letterSpacing = 2.sp,
            maxLines = 1,
        )
    }
}
