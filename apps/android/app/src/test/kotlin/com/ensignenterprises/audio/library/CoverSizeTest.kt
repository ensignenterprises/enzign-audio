package com.ensignenterprises.audio.library

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.connection.PairedOrigin
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CoverSizeTest {
    private val asked = mutableListOf<String?>()

    /** A server that sends each cover at the size [answer] picks. */
    private fun artwork(answer: (Int) -> Int): LibraryArtwork {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val size = chain.request().url.queryParameter("size")
                    asked.add(size)
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("synthetic")
                        .body("${answer(checkNotNull(size).toInt())}".toResponseBody("image/jpeg".toMediaType()))
                        .build()
                }.build()
        val api = PairedOrigin.api(client).createService(LibraryApi::class.java)
        return LibraryArtwork(api) { FakeImage(String(it).toInt()) }
    }

    @Test
    fun asksForTheSmallestCoverThatLooksSharp() {
        val sizes = mapOf(54 to 192, 162 to 192, 225 to 192, 226 to 384, 366 to 384, 452 to 768, Int.MAX_VALUE to 768)
        sizes.forEach { (pixels, size) -> assertEquals("$pixels pixels", size, coverSize(pixels)) }
    }

    @Test
    fun aLargerCoverServesSmallerPlacesButNotTheReverse() =
        runBlocking {
            val artwork = artwork { it }
            val row = requireNotNull(artwork.load(ALBUM, 192))
            assertNull(artwork.cached(ALBUM, 384))
            assertSame(row, artwork.smaller(ALBUM))
            val player = requireNotNull(artwork.load(ALBUM, 768))
            assertSame(row, artwork.load(ALBUM, 192))
            assertSame(player, artwork.load(ALBUM, 384))
            assertEquals(listOf("192", "768"), asked)
        }

    @Test
    fun anOlderServerSendsEachCoverOnce() =
        runBlocking {
            val artwork = artwork { 768 }
            val row = requireNotNull(artwork.load(ALBUM, 192))
            assertSame(row, artwork.load(ALBUM, 384))
            assertSame(row, artwork.load(ALBUM, 768))
            assertEquals(listOf("192"), asked)
        }

    @Test
    fun aSmallOriginalIsNotAskedForAgain() =
        runBlocking {
            val artwork = artwork { 100 }
            val player = requireNotNull(artwork.load(ALBUM, 768))
            assertSame(player, artwork.load(ALBUM, 768))
            assertEquals(1, asked.size)
        }

    private class FakeImage(
        edge: Int,
    ) : ImageBitmap {
        override val width = edge
        override val height = edge
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha = false
        override val config = ImageBitmapConfig.Argb8888

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit

        override fun prepareToDraw() = Unit
    }

    private companion object {
        const val ALBUM = "album/synthetic"
    }
}
