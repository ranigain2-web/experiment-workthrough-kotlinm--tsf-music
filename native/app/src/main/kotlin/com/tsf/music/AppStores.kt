package com.tsf.music

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import com.tsf.music.core.database.AppContentDb
import com.tsf.music.core.database.ContentStore
import com.tsf.music.core.database.MemoryTagRow
import com.tsf.music.core.model.Track
import com.tsf.music.core.network.NetworkRuntime
import com.tsf.music.feature.ai.AiImageLoader
import com.tsf.music.feature.ai.GenreImageLoader
import com.tsf.music.feature.core.contracts.PulsePaletteSource
import com.tsf.music.feature.core.library.MemoryTag
import com.tsf.music.feature.core.library.MemoryTagsStore
import com.tsf.music.feature.core.player.Bookmark
import com.tsf.music.feature.core.player.BookmarksStore
import com.tsf.music.feature.core.theme.DynamicPalette
import com.tsf.music.feature.core.theme.PaletteExtractor
import com.tsf.music.feature.core.theme.PaletteMath
import com.tsf.music.feature.core.theme.PixelImage
import com.tsf.music.feature.core.theme.PulseArtworkDecoder
import com.tsf.music.feature.core.components.PulseImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.asImageBitmap
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real app adapters over the shipped `:core:database` content facade + a real
 * HTTP artwork pipeline. Nothing is a fake: memory tags and bookmarks persist
 * through the real SQLite content store, artwork and palettes are fetched and
 * decoded over the network on the IO dispatcher.
 */

/** Memory tags → real ContentStore SQLite table. */
class AppMemoryTagsStore(private val content: ContentStore) : MemoryTagsStore {

    override suspend fun get(id: String): MemoryTag? {
        val row = content.listTags().firstOrNull { it.id == id } ?: return null
        return row.toMemoryTag()
    }

    override suspend fun all(): List<MemoryTag> =
        content.listTags().mapNotNull { it.toMemoryTag() }

    override suspend fun put(tag: MemoryTag) {
        // The content facade creates rows keyed by (recordingKey, at, note);
        // id-keyed re-put maps onto a fresh attach (honest append semantics).
        content.attachTag(tag.recordingKey, tag.at, tag.note)
    }

    override suspend fun del(id: String) {
        content.removeTag(id)
    }

    private fun MemoryTagRow.toMemoryTag() = MemoryTag(
        id = id,
        recordingKey = recordingKey,
        lat = lat,
        lng = lng,
        at = at,
        photoUri = photoUri,
        note = note,
    )
}

/**
 * Bookmarks → real ContentStore SQLite table. The per-track reads use the
 * facade directly; the whole-list read walks the app-KV-tracked set of
 * bookmarked recording keys (the facade has no enumerate-all seam).
 */
class AppBookmarksStore(
    private val content: ContentStore,
    private val kv: com.tsf.music.core.database.KeyValueStore,
) : BookmarksStore {

    override suspend fun forTrack(recordingKey: String): List<Bookmark> =
        content.listBookmarks(recordingKey).map { it.toBookmark() }

    override suspend fun all(): List<Bookmark> =
        trackedKeys().flatMap { key -> content.listBookmarks(key) }.map { it.toBookmark() }

    override suspend fun put(b: Bookmark) {
        // The facade's add() owns deterministic ids, whole-second snapping,
        // note sanitization and the per-track/total caps (E8).
        val positionMs = b.positionMs.toLong().coerceAtLeast(0L)
        content.addBookmark(b.recordingKey, positionMs, b.note, b.createdAt)
        rememberKey(b.recordingKey)
    }

    override suspend fun del(id: String) {
        content.removeBookmark(id)
    }

    private fun trackedKeys(): List<String> =
        kv.get(BOOKMARK_KEYS_KV)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

    private fun rememberKey(recordingKey: String) {
        val keys = trackedKeys().toMutableList()
        if (recordingKey !in keys) {
            keys += recordingKey
            kv.set(BOOKMARK_KEYS_KV, keys.joinToString("\n"))
        }
    }

    private fun com.tsf.music.core.database.BookmarkRow.toBookmark() = Bookmark(
        id = id,
        recordingKey = recordingKey,
        positionMs = positionMs.toDouble(),
        note = note,
        createdAt = createdAt,
    )

    private companion object {
        const val BOOKMARK_KEYS_KV = "tsf.bookmarkKeys.v1"
    }
}

/** Real artwork fetch + decode (30s connect / 20s read), bitmap → pixels. */
object ArtworkPipeline {

    suspend fun fetchBitmap(uri: String): Bitmap? = withContext(Dispatchers.IO) {
        if (uri.isBlank() || !uri.startsWith("http")) return@withContext null
        val connection = try {
            (URL(uri).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 20_000
            }
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("artwork.fetch.open", t)
            return@withContext null
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                NetworkRuntime.bestEffortFailure(
                    "artwork.fetch",
                    IllegalStateException("HTTP $code for $uri"),
                )
                return@withContext null
            }
            val bytes = connection.inputStream?.use { stream -> stream.readBytes() }
            if (bytes == null || bytes.isEmpty()) return@withContext null
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
            Bitmap.createScaledBitmap(decoded, 64, 64, true)
        } catch (t: Throwable) {
            NetworkRuntime.bestEffortFailure("artwork.fetch.io", t)
            null
        } finally {
            connection.disconnect()
        }
    }
}

/** PaletteExtractor decoder over the real artwork pipeline. */
class AppArtworkDecoder : PulseArtworkDecoder {
    override suspend fun decode(tinyUrl: String): PixelImage? {
        val bitmap = ArtworkPipeline.fetchBitmap(tinyUrl) ?: return null
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val rgba = ByteArray(width * height * 4)
        for (i in pixels.indices) {
            val p = pixels[i]
            rgba[i * 4] = Color.red(p).toByte()
            rgba[i * 4 + 1] = Color.green(p).toByte()
            rgba[i * 4 + 2] = Color.blue(p).toByte()
            rgba[i * 4 + 3] = Color.alpha(p).toByte()
        }
        return PixelImage(width = width, height = height, rgba = rgba)
    }
}

/**
 * Real PULSE artwork loader: HTTP fetch → BitmapFactory decode → Compose
 * Image. Until the bitmap lands the slot renders a paper-colored
 * placeholder — never a spinner.
 */
class AppImageLoader : PulseImageLoader {

    @androidx.compose.runtime.Composable
    override fun Render(uri: String, contentDescription: String?, modifier: androidx.compose.ui.Modifier) {
        androidx.compose.foundation.Image(
            bitmap = rememberBitmap(uri),
            contentDescription = contentDescription,
            modifier = modifier,
        )
    }

    @androidx.compose.runtime.Composable
    override fun RenderSettled(
        uri: String,
        contentDescription: String?,
        modifier: androidx.compose.ui.Modifier,
        onSettled: (Boolean) -> Unit,
    ) {
        androidx.compose.foundation.Image(
            bitmap = rememberBitmap(uri, onSettled),
            contentDescription = contentDescription,
            modifier = modifier,
        )
    }
}

/** Real artwork loader for the AI surfaces (:feature:ai seam). */
class AppAiImageLoader : AiImageLoader {

    @androidx.compose.runtime.Composable
    override fun Render(uri: String, seed: String, size: androidx.compose.ui.unit.Dp, modifier: androidx.compose.ui.Modifier) {
        androidx.compose.foundation.Image(
            bitmap = rememberBitmap(uri),
            contentDescription = null,
            modifier = modifier,
        )
    }
}

/** Real artwork loader for the genre map bubbles (:feature:ai seam). */
class AppGenreImageLoader : GenreImageLoader {

    @androidx.compose.runtime.Composable
    override fun Render(uri: String, genre: String, size: androidx.compose.ui.unit.Dp, modifier: androidx.compose.ui.Modifier) {
        androidx.compose.foundation.Image(
            bitmap = rememberBitmap(uri),
            contentDescription = genre,
            modifier = modifier,
        )
    }
}

@androidx.compose.runtime.Composable
private fun rememberBitmap(
    uri: String,
    onSettled: ((Boolean) -> Unit)? = null,
): androidx.compose.ui.graphics.ImageBitmap {
    val state = androidx.compose.runtime.remember(uri) {
        androidx.compose.runtime.mutableStateOf(paperPlaceholder())
    }
    androidx.compose.runtime.LaunchedEffect(uri) {
        val fetched = ArtworkPipeline.fetchBitmap(uri)
        state.value = fetched?.asImageBitmap() ?: paperPlaceholder()
        onSettled?.invoke(fetched != null)
    }
    return state.value
}

private fun paperPlaceholder(): androidx.compose.ui.graphics.ImageBitmap {
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    Canvas(bitmap).drawColor(Color.rgb(236, 234, 223))
    return bitmap.asImageBitmap()
}

/** Palette source used by Player/Collection dynamic washes. */
class AppPaletteSource(decoder: PulseArtworkDecoder) : PulsePaletteSource {
    private val extractor = PaletteExtractor(decoder)

    override suspend fun paletteFor(track: Track): DynamicPalette {
        val uri = track.artwork
        if (uri.isBlank()) return PaletteMath.fallbackPalette(track.id)
        return extractor.extract(uri, track.id)
    }
}
