package com.ensignenterprises.audio.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import com.ensignenterprises.audio.api.apis.LibraryApi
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
    val artwork = remember(api, decode) { LibraryArtwork(api, decode) }
    CompositionLocalProvider(LocalArtwork provides artwork, content = content)
}

@Composable
internal fun libraryImage(item: String?): ImageBitmap? {
    val artwork = LocalArtwork.current
    if (artwork == null || item == null) return null
    return key(artwork, item) {
        val image by produceState(artwork.cached(item)) { value = artwork.load(item) }
        image
    }
}

internal const val COVER_MAX_EDGE = 768

internal class LibraryArtwork(
    private val api: LibraryApi,
    private val decode: (ByteArray) -> ImageBitmap?,
) {
    private val misses = LinkedHashMap<String, Long>(MISS_LIMIT, LOAD_FACTOR, true)
    private val slots = Semaphore(2)
    private val images = LinkedHashMap<String, ImageBitmap>(INITIAL_IMAGES, LOAD_FACTOR, true)
    private var bytesUsed = 0

    fun cached(item: String): ImageBitmap? = synchronized(images) { images[item] }

    private fun cache(
        item: String,
        image: ImageBitmap,
    ) = synchronized(images) {
        bytesUsed -= images.put(item, image)?.bytes ?: 0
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

    suspend fun load(item: String): ImageBitmap? {
        val hit = cached(item)
        if (hit != null || missing(item)) return hit
        return withContext(Dispatchers.IO) {
            slots.withPermit {
                cached(item) ?: if (missing(item)) null else fetch(item)?.also { cache(item, it) }
            }
        }
    }

    private suspend fun fetch(item: String): ImageBitmap? =
        try {
            val kind = item.substringBefore('/')
            val id = item.substringAfter('/')
            api.getLibraryCover(kind, id).use { body -> decode(body.bytes()) }
        } catch (error: HttpException) {
            if (error.code() == HTTP_NOT_FOUND) markMissing(item)
            null
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val LOAD_FACTOR = 0.75f
        const val INITIAL_IMAGES = 16
        const val MISS_LIMIT = 512
        const val MISS_TTL_MS = 60_000L
        const val CACHE_BYTES = 16 * 1024 * 1024
        val ImageBitmap.bytes get() = width * height * 4

        fun now() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
    }
}
