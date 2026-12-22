package com.tsf.music

import com.tsf.music.feature.core.share.PulseImageShareRequest
import com.tsf.music.feature.core.share.PulseImageShareResult
import com.tsf.music.feature.core.share.PulseShareCardData
import com.tsf.music.feature.core.share.PulseShareHost
import com.tsf.music.feature.core.share.PulseSharePlatform

/** Full-fidelity test host recording every production share handoff. */
internal class RecordingShareHost(
    override val platform: PulseSharePlatform = PulseSharePlatform.NATIVE,
    var captureResult: String? = "file:///cache/tsf-share-card.png",
    var imageResult: PulseImageShareResult = PulseImageShareResult.SHARED,
    var textResult: Boolean = true,
    var textError: Exception? = null,
) : PulseShareHost {
    val cards = mutableListOf<PulseShareCardData>()
    val images = mutableListOf<PulseImageShareRequest>()
    val texts = mutableListOf<String>()
    val titledTexts = mutableListOf<Pair<String, String>>()

    override suspend fun captureCard(card: PulseShareCardData): String? {
        cards += card
        return captureResult
    }

    override suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult {
        images += request
        return imageResult
    }

    override suspend fun shareText(text: String): Boolean {
        texts += text
        textError?.let { throw it }
        return textResult
    }

    override suspend fun shareText(text: String, title: String): Boolean {
        texts += text
        titledTexts += text to title
        textError?.let { throw it }
        return textResult
    }
}
