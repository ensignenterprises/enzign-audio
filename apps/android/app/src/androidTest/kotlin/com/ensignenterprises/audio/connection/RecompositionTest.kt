package com.ensignenterprises.audio.connection

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import com.ensignenterprises.audio.api.apis.EbooksApi
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.library.Cover
import com.ensignenterprises.audio.library.WithLibraryArtwork
import com.ensignenterprises.audio.library.decodeAndroidCover
import com.ensignenterprises.audio.platform.AndroidScreenEffects
import com.ensignenterprises.audio.playlists.AddToPlaylistDialog
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.reader.ReaderLibraryState
import com.ensignenterprises.audio.reader.SharedShelf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Redrawing a screen must not ask the server again. These use Retrofit's real proxies, which aren't
 * equal even to themselves; a hand-written fake would pass with the endless loading they caused.
 */
class RecompositionTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val requests = CopyOnWriteArrayList<String>()
    private var draws by mutableIntStateOf(0)

    private val server =
        PairedOrigin.api(
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val path = request.url.encodedPath.removePrefix("/api/v1/")
                    requests.add(path)
                    val body = answers[path]
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (body == null) 404 else 200)
                        .message("synthetic")
                        .body(body.orEmpty().toResponseBody("application/json".toMediaType()))
                        .build()
                }.build(),
        )

    @Test
    fun sharedBooksLoadOnceAndShow() {
        val api = server.createService(EbooksApi::class.java)
        show {
            val storage = LocalReader.current.storage
            SharedShelf(api, owner = draws % 2 == 1, remember { ReaderLibraryState(storage) }, libraryKey = null) {}
        }
        val book = rule.onAllNodesWithContentDescription("Synthetic book")
        rule.waitUntil(10_000) { book.fetchSemanticsNodes().isNotEmpty() }
        redraw()
        assertEquals(1, requests.count { it == "ebooks" })
    }

    @Test
    fun aCoverLoadsOnce() {
        val api = server.createService(LibraryApi::class.java)
        show {
            val title = "Album $draws" // Read here, so a redraw reaches WithLibraryArtwork itself.
            WithLibraryArtwork(api, ::decodeAndroidCover) { Cover(title, itemKey = "album/test") }
        }
        rule.waitUntil(10_000) { requests.isNotEmpty() }
        redraw()
        assertEquals(listOf("library/covers/album/test"), requests.toList())
    }

    @Test
    fun thePlaylistPickerLoadsOnce() {
        val api = server.createService(PlaylistsApi::class.java)
        show { AddToPlaylistDialog(api, "track-$draws") {} }
        rule.waitUntil(10_000) { requests.isNotEmpty() }
        redraw()
        assertEquals(listOf("me/playlists"), requests.toList())
    }

    private fun show(content: @Composable () -> Unit) =
        rule.setContent {
            AndroidScreenEffects {
                Text("Draw $draws")
                content()
            }
        }

    private fun redraw() =
        repeat(3) {
            rule.runOnUiThread { draws++ }
            rule.waitForIdle()
        }

    private companion object {
        val answers =
            mapOf(
                "ebooks" to """{"items":[{"id":"1","title":"Synthetic book","format":"epub","sizeBytes":1}]}""",
                "me/ebooks/1" to """{"revision":0,"chapter":0,"item":0,"offset":0,"percent":0,"marks":[]}""",
                "me/playlists" to """{"items":[]}""",
            )
    }
}
