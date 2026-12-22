package com.tsf.music

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import com.tsf.music.feature.core.share.PulseImageShareRequest
import com.tsf.music.feature.core.share.PulseImageShareResult
import com.tsf.music.feature.core.share.PulseShareCardData
import com.tsf.music.feature.core.share.PulseShareHost
import com.tsf.music.feature.core.share.PulseSharePlatform
import com.tsf.music.feature.core.share.ShareCardSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * The production Android implementation of [PulseShareHost] (#100/#101):
 *
 * - [captureCard] renders the off-screen PULSE card snapshot into a real
 *   1080×1080 PNG under `cacheDir/share/`;
 * - [shareImage] hands the PNG to `Intent.ACTION_SEND` via a FileProvider URIs
 *   and the native chooser (`TSF MUSIC`);
 * - [shareText] puts the complete untruncated payload on the clipboard and
 *   opens the text share chooser; if no share target exists it keeps the
 *   clipboard copy and reports an honest status through [statusSink].
 *
 * No payload is ever shortened into a transient toast here.
 */
class AndroidPulseShareHost(
    context: Context,
    private val clipboard: ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager,
    private val shareLauncher: ((Intent) -> Unit)? = null,
    private val statusSink: (String) -> Unit = { message ->
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_SHORT).show()
    },
    private val artworkLoader: (String) -> Bitmap? = { uri -> loadArtworkBitmap(context, uri) },
) : PulseShareHost {

    private val appContext: Context = context.applicationContext

    override val platform: PulseSharePlatform = PulseSharePlatform.NATIVE

    override suspend fun captureCard(card: PulseShareCardData): String? = withContext(Dispatchers.IO) {
        try {
            val bitmap = renderCardBitmap(card)
            val dir = File(appContext.cacheDir, SHARE_DIR).apply { mkdirs() }
            val out = File(dir, "${ShareCardSpec.CAPTURE_FILE_NAME}.${ShareCardSpec.CAPTURE_FORMAT}")
            val ok = FileOutputStream(out).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bitmap.recycle()
            if (!ok || !out.exists() || out.length() <= 0L) null else Uri.fromFile(out).toString()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "Could not render the PULSE share card", e)
            null
        }
    }

    override suspend fun shareImage(request: PulseImageShareRequest): PulseImageShareResult {
        val stream = shareableUri(request.uri) ?: return PulseImageShareResult.UNAVAILABLE
        val send = Intent(Intent.ACTION_SEND).apply {
            type = request.mimeType
            putExtra(Intent.EXTRA_STREAM, stream)
            clipData = ClipData.newUri(appContext.contentResolver, request.dialogTitle, stream)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, request.dialogTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val launched = launch(chooser)
        return if (launched) PulseImageShareResult.SHARED else PulseImageShareResult.UNAVAILABLE
    }

    override suspend fun shareText(text: String): Boolean = shareText(text, "")

    override suspend fun shareText(text: String, title: String): Boolean {
        val explicitTitle = title.takeIf { it.isNotBlank() }
        val chooserTitle = explicitTitle ?: ShareCardSpec.SHARE_DIALOG_TITLE
        // The complete payload is always placed on the clipboard as a usable
        // fallback (and remains pasteable after the share sheet dismisses).
        val copied = copyToClipboard(text, explicitTitle ?: ShareCardSpec.SHARE_DIALOG_TITLE)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (explicitTitle != null) {
                putExtra(Intent.EXTRA_TITLE, explicitTitle)
                putExtra(Intent.EXTRA_SUBJECT, explicitTitle)
            }
            clipData = ClipData.newPlainText(explicitTitle ?: ShareCardSpec.SHARE_DIALOG_TITLE, text)
        }
        val chooser = Intent.createChooser(send, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val shared = launch(chooser)
        if (!shared && copied) statusSink(CLIPBOARD_FALLBACK_STATUS)
        return shared || copied
    }

    private fun launch(intent: Intent): Boolean = try {
        if (shareLauncher != null) {
            shareLauncher.invoke(intent)
        } else {
            appContext.startActivity(intent)
        }
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        Log.w(TAG, "No Android share target available", e)
        false
    }

    private fun copyToClipboard(text: String, label: String): Boolean {
        val manager = clipboard ?: return false
        return try {
            manager.setPrimaryClip(ClipData.newPlainText(label, text))
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "Could not copy share payload to clipboard", e)
            false
        }
    }

    private fun shareableUri(raw: String): Uri? {
        if (raw.isBlank()) return null
        val parsed = Uri.parse(raw)
        return when (parsed.scheme?.lowercase(Locale.ROOT)) {
            "content" -> parsed
            "file" -> {
                val file = parsed.path?.let { File(it) } ?: return null
                if (!file.exists()) return null
                try {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.share", file)
                } catch (e: Exception) {
                    Log.w(TAG, "FileProvider cannot expose share card", e)
                    null
                }
            }
            null -> {
                val file = File(raw)
                if (!file.exists()) return null
                try {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.share", file)
                } catch (e: Exception) {
                    Log.w(TAG, "FileProvider cannot expose share card", e)
                    null
                }
            }
            else -> null
        }
    }

    private fun renderCardBitmap(card: PulseShareCardData): Bitmap {
        val px = ShareCardSpec.CAPTURE_SIZE_PX.toFloat()
        val scale = px / ShareCardSpec.CARD_SIZE_DP.toFloat()
        val bitmap = Bitmap.createBitmap(px.toInt(), px.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(PAPER)

        val border = ShareCardSpec.BORDER_WIDTH_DP * scale
        val padding = ShareCardSpec.PADDING_DP * scale
        val shadow = ShareCardSpec.SHADOW_OFFSET_DP * scale
        val cardRight = px - shadow
        val cardBottom = px - shadow

        // Hard offset shadow + paper card + 3dp ink border.
        canvas.drawRect(
            shadow,
            shadow,
            px,
            px,
            Paint().apply { color = SHADOW },
        )
        canvas.drawRect(
            border,
            border,
            cardRight - border,
            cardBottom - border,
            Paint().apply { color = PAPER },
        )
        canvas.drawRect(
            border / 2f,
            border / 2f,
            cardRight - border / 2f,
            cardBottom - border / 2f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = border
                color = INK
            },
        )

        val left = border + padding
        val right = cardRight - border - padding
        val contentWidth = right - left
        var y = border + padding

        // Masthead: acid mark + TSF MUSIC / NOW PLAYING.
        val mark = 18f * scale
        val markTop = y + 3f * scale
        canvas.drawRect(left, markTop, left + mark, markTop + mark, Paint().apply { color = ACID })
        val display = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val mono = Typeface.create("monospace", Typeface.BOLD)
        val brandPaint = textPaint(17f * scale, INK, display).apply {
            letterSpacing = 0.12f
        }
        canvas.drawText("TSF MUSIC", left + 28f * scale, y + 19f * scale, brandPaint)
        val statePaint = textPaint(11f * scale, INK40, mono).apply {
            textAlign = Paint.Align.RIGHT
            letterSpacing = 0.1f
        }
        canvas.drawText("NOW PLAYING", right, y + 19f * scale, statePaint)
        y += 42f * scale

        // Artwork box (dominant, 240dp tall).
        val artRect = RectF(left, y, right, y + 240f * scale)
        canvas.drawRect(artRect, Paint().apply { color = PAPER2 })
        canvas.drawRect(
            artRect,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * scale
                color = INK
            },
        )
        val artwork = card.artwork.takeIf { it.isNotBlank() }?.let { artworkLoader(it) }
        if (artwork != null) {
            val inset = 2f * scale
            val dst = RectF(
                artRect.left + inset,
                artRect.top + inset,
                artRect.right - inset,
                artRect.bottom - inset,
            )
            canvas.drawBitmap(
                artwork,
                Rect(0, 0, artwork.width, artwork.height),
                dst,
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        } else {
            val notePaint = textPaint(64f * scale, INK16, display).apply {
                textAlign = Paint.Align.CENTER
            }
            val baseline = artRect.centerY() - (notePaint.ascent() + notePaint.descent()) / 2f
            canvas.drawText("\u266A", artRect.centerX(), baseline, notePaint)
        }
        y = artRect.bottom + 14f * scale

        // The line being sung right now, if any.
        val lyric = ShareCardSpec.sanitizeLyricLine(card.lyricLine)
        if (lyric != null) {
            canvas.drawText(
                "THE LINE RIGHT NOW",
                left,
                y + 10f * scale,
                textPaint(10f * scale, ORANGE_DEEP, mono).apply { letterSpacing = 0.12f },
            )
            y += 18f * scale
            val lyricPaint = textPaint(19f * scale, INK, display)
            y = drawWrappedText(canvas, lyric, left, y, contentWidth, lyricPaint, 2, 24f * scale)
            y += 6f * scale
        }

        // Title fitted per the pure spec, then artist.
        val title = card.title.trim()
        val titlePaint = textPaint(
            ShareCardSpec.fitTitleSize(title).toFloat() * scale,
            INK,
            display,
        )
        y = drawWrappedText(
            canvas,
            title,
            left,
            y,
            contentWidth,
            titlePaint,
            2,
            (ShareCardSpec.fitTitleSize(title) + 4).toFloat() * scale,
        )
        y += 4f * scale
        val artistPaint = textPaint(15f * scale, INK60, Typeface.create("monospace", Typeface.NORMAL)).apply {
            letterSpacing = 0.06f
        }
        canvas.drawText(
            ellipsize(card.artist.trim(), artistPaint, contentWidth),
            left,
            y + 15f * scale,
            artistPaint,
        )

        // Foot rule + provenance pinned to the bottom inset.
        val ruleY = cardBottom - border - padding - 38f * scale
        canvas.drawRect(left, ruleY, right, ruleY + 2f * scale, Paint().apply { color = INK })
        canvas.drawText(
            "SHARED FROM TSF MUSIC",
            left,
            ruleY + 22f * scale,
            textPaint(10f * scale, INK40, mono).apply { letterSpacing = 0.12f },
        )
        return bitmap
    }

    private fun textPaint(size: Float, color: Int, typeface: Typeface): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            this.typeface = typeface
        }

    private fun drawWrappedText(
        canvas: Canvas,
        text: String,
        left: Float,
        top: Float,
        maxWidth: Float,
        paint: Paint,
        maxLines: Int,
        lineHeight: Float,
    ): Float {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return top
        val lines = ArrayList<String>()
        var current = ""
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (current.isEmpty() || paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                lines.add(current)
                current = word
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        val shown = lines.take(maxLines).toMutableList()
        for (index in shown.indices) {
            if (paint.measureText(shown[index]) > maxWidth || (index == shown.lastIndex && lines.size > maxLines)) {
                shown[index] = ellipsize(shown[index], paint, maxWidth)
            }
        }
        var y = top
        for (line in shown) {
            canvas.drawText(line, left, y - paint.ascent(), paint)
            y += lineHeight
        }
        return y
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "\u2026"
        var end = text.length
        while (end > 0 && paint.measureText(text.substring(0, end).trimEnd() + ellipsis) > maxWidth) {
            end -= 1
        }
        return text.substring(0, end).trimEnd() + ellipsis
    }

    companion object {
        const val CLIPBOARD_FALLBACK_STATUS = "SHARE UNAVAILABLE \u2014 COPIED TO CLIPBOARD"
        private const val TAG = "TsfShareHost"
        private const val SHARE_DIR = "share"

        private const val PAPER = 0xFFF4F1EA.toInt()
        private const val PAPER2 = 0xFFECEADF.toInt()
        private const val INK = 0xFF161513.toInt()
        private const val INK16 = 0x29161513
        private const val INK40 = 0x99161513.toInt()
        private const val INK60 = 0x9E161513.toInt()
        private const val ORANGE_DEEP = 0xFFC23A00.toInt()
        private const val ACID = 0xFFD9FF3D.toInt()
        private const val SHADOW = 0xC7161513.toInt()

        private fun loadArtworkBitmap(context: Context, raw: String): Bitmap? {
            return try {
                val uri = Uri.parse(raw)
                when (uri.scheme?.lowercase(Locale.ROOT)) {
                    "content" -> context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                    "file" -> uri.path?.let { BitmapFactory.decodeFile(it) }
                    "http", "https" -> {
                        val connection = URL(raw).openConnection() as? HttpURLConnection ?: return null
                        connection.connectTimeout = 800
                        connection.readTimeout = 800
                        try {
                            if (connection.responseCode in 200..299) {
                                connection.inputStream.use { stream -> BitmapFactory.decodeStream(stream) }
                            } else {
                                null
                            }
                        } finally {
                            connection.disconnect()
                        }
                    }
                    else -> null
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not decode share-card artwork", e)
                null
            }
        }
    }
}
