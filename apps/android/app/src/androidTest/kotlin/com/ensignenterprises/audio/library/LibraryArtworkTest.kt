package com.ensignenterprises.audio.library

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class LibraryArtworkTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val requests = CopyOnWriteArrayList<String>()

    private fun api(): LibraryApi {
        val pixels = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        pixels.eraseColor(Color.GREEN)
        val buffer = ByteArrayOutputStream()
        pixels.compress(Bitmap.CompressFormat.JPEG, 95, buffer)
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    requests.add(request.url.encodedPath)
                    val found = request.url.encodedPath.endsWith("/test")
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (found) 200 else 404)
                        .message("synthetic")
                        .body(buffer.toByteArray().toResponseBody("image/jpeg".toMediaType()))
                        .build()
                }.build()
        return PairedOrigin.api(client).createService(LibraryApi::class.java)
    }

    @Test
    fun loadsTheCoverFromThePairedApi() {
        val library = api()
        rule.setContent {
            WithLibraryArtwork(library, ::decodeAndroidCover) {
                Cover("Synthetic album", Modifier.size(160.dp).testTag("art"), itemKey = "album/test")
            }
        }
        rule.waitUntil(5000) {
            rule
                .onNodeWithTag("art")
                .captureToImage()
                .toPixelMap()[50, 50]
                .green > 0.98f
        }
        assertEquals(listOf("/api/v1/library/covers/album/test"), requests.toList())
    }

    @Test
    fun cacheLivesOnlyForOnePairingAndMissingArtworkFallsBack() =
        runBlocking {
            val library = api()
            val first = LibraryArtwork(library, ::decodeAndroidCover)
            val cover = requireNotNull(first.load("book/test"))
            assertSame(cover, first.cached("book/test"))
            assertSame(cover, first.load("book/test"))
            assertEquals(1, requests.size)
            LibraryArtwork(library, ::decodeAndroidCover).load("book/test")
            assertEquals(2, requests.size)
            assertNull(first.load("track/missing"))
            assertNull(first.load("track/missing"))
            assertEquals(3, requests.size)
        }
}
