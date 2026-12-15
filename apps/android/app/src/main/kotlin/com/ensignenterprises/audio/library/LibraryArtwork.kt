package com.ensignenterprises.audio.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.ensignenterprises.audio.api.apis.LibraryApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

// The connected library owns the cache. Forgetting the pairing drops its
// images too. No titles, paths or artwork go to an outside image service.
private val LocalArtwork = staticCompositionLocalOf<LibraryArtwork?> { null }

@Composable
internal fun WithLibraryArtwork(
    api: LibraryApi,
    content: @Composable () -> Unit,
) {
    val artwork = remember(api) { LibraryArtwork(api) }
    CompositionLocalProvider(LocalArtwork provides artwork, content = content)
}

@Composable
internal fun libraryImage(item: String?): ImageBitmap? {
    val artwork = LocalArtwork.current
    if (artwork == null || item == null) return null
    return key(artwork, item) {
        val image by produceState<ImageBitmap?>(null) {
            value = artwork.load(item)?.asImageBitmap()
        }
        image
    }
}

internal class LibraryArtwork(
    private val api: LibraryApi,
) {
    private val slots = Semaphore(2)
    private val images =
        object : LruCache<String, Bitmap>(CACHE_BYTES) {
            override fun sizeOf(
                key: String,
                value: Bitmap,
            ) = value.allocationByteCount
        }

    suspend fun load(item: String): Bitmap? =
        withContext(Dispatchers.IO) {
            slots.withPermit {
                images.get(item) ?: loadLibrary {
                    api.getLibraryCover(item.substringBefore('/'), item.substringAfter('/')).use { body ->
                        val bytes = body.bytes()
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth in 1..EDGE && bounds.outHeight in 1..EDGE) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } else {
                            null
                        }
                    }
                }?.also { images.put(item, it) }
            }
        }

    private companion object {
        const val EDGE = 768
        const val CACHE_BYTES = 16 * 1024 * 1024
    }
}
