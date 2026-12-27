package com.ensignenterprises.audio.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.connection.apiKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.util.concurrent.TimeUnit

// The connected library owns the cache. Forgetting the pairing drops its images too.
private val LocalArtwork = staticCompositionLocalOf<LibraryArtwork?> { null }

@Composable
internal fun WithLibraryArtwork(
    api: LibraryApi,
    decode: (ByteArray) -> ImageBitmap?,
    content: @Composable () -> Unit,
) {
    val artwork = remember(apiKey(api), decode) { LibraryArtwork(api, decode) }
    CompositionLocalProvider(LocalArtwork provides artwork, content = content)
}

/** The picture for [item], sharp when its longest side is [edge]. */
@Composable
internal fun libraryImage(
    item: String?,
    edge: Dp,
): ImageBitmap? {
    val artwork = LocalArtwork.current
    if (artwork == null || item == null) return null
    val size = coverSize(with(LocalDensity.current) { edge.roundToPx() })
    return key(artwork, item, size) {
        // Another size shows until this one arrives.
        val image by produceState(artwork.cached(item, size) ?: artwork.smaller(item)) {
            value = artwork.load(item, size) ?: value
        }
        image
    }
}

internal const val COVER_MAX_EDGE = 768
private const val SHELF_EDGE = 384
private const val ROW_EDGE = 192

/** The sizes the server prepares. Asking only for these keeps one copy of each. */
private val coverSizes = listOf(ROW_EDGE, SHELF_EDGE, COVER_MAX_EDGE)

/** Nobody sees a cover enlarged by a sixth, and the next size is several times the download. */
internal fun coverSize(pixels: Int): Int = coverSizes.firstOrNull { it >= pixels * SHARP_ENOUGH } ?: COVER_MAX_EDGE

private const val SHARP_ENOUGH = 0.85f

internal class LibraryArtwork(
    private val api: LibraryApi,
    private val decode: (ByteArray) -> ImageBitmap?,
) {
    private val misses = LinkedHashMap<String, Long>(MISS_LIMIT, LOAD_FACTOR, true)
    private val slots = Semaphore(PARALLEL_LOADS)
    private val images = LinkedHashMap<Pair<String, Int>, ImageBitmap>(INITIAL_IMAGES, LOAD_FACTOR, true)
    private var bytesUsed = 0

    /** A picture with at least the detail of [size]. */
    fun cached(
        item: String,
        size: Int = COVER_MAX_EDGE,
    ): ImageBitmap? =
        synchronized(images) {
            coverSizes.filter { it >= size }.firstNotNullOfOrNull { images[item to it] }
        }

    fun smaller(item: String): ImageBitmap? = cached(item, coverSizes.first())

    private fun cache(
        item: String,
        size: Int,
        image: ImageBitmap,
    ) = synchronized(images) {
        // A server from before sizes always sends the largest.
        val actual = maxOf(size, coverSize(maxOf(image.width, image.height)))
        bytesUsed -= images.put(item to actual, image)?.bytes ?: 0
        bytesUsed += image.bytes
        val oldest = images.entries.iterator()
        while (bytesUsed > CACHE_BYTES) {
            bytesUsed -= oldest.next().value.bytes
            oldest.remove()
        }
    }

    private fun missing(item: String): Boolean =
        synchronized(misses) {
            misses[item]?.let { now() < it } == true
        }

    private fun markMissing(item: String) =
        synchronized(misses) {
            misses[item] = now() + MISS_TTL_MS
            if (misses.size > MISS_LIMIT) misses.remove(misses.keys.first())
        }

    suspend fun load(
        item: String,
        size: Int = COVER_MAX_EDGE,
    ): ImageBitmap? {
        val hit = cached(item, size)
        if (hit != null || missing(item)) return hit
        return withContext(Dispatchers.IO) {
            slots.withPermit {
                cached(item, size) ?: if (missing(item)) null else fetch(item, size)?.also { cache(item, size, it) }
            }
        }
    }

    private suspend fun fetch(
        item: String,
        size: Int,
    ): ImageBitmap? =
        try {
            val kind = item.substringBefore('/')
            val id = item.substringAfter('/')
            api.getLibraryCover(kind, id, size).use { body -> decode(body.bytes()) }
        } catch (error: HttpException) {
            if (error.code() == HTTP_NOT_FOUND) markMissing(item)
            null
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val PARALLEL_LOADS = 4
        const val LOAD_FACTOR = 0.75f
        const val INITIAL_IMAGES = 16
        const val MISS_LIMIT = 512
        const val MISS_TTL_MS = 60_000L
        const val CACHE_BYTES = 16 * 1024 * 1024
        val ImageBitmap.bytes get() = width * height * 4

        fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    }
}
