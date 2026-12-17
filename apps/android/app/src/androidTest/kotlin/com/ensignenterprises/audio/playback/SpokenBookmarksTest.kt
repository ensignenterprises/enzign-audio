package com.ensignenterprises.audio.playback

import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.connection.PairedOrigin
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class SpokenBookmarksTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val saves = CopyOnWriteArrayList<String>()
    private val loads = AtomicInteger()

    private fun api(): ProgressApi {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val get = request.method == "GET"
                    if (get) loads.incrementAndGet()
                    if (!get) {
                        val buffer = Buffer()
                        requireNotNull(request.body).writeTo(buffer)
                        saves.add(buffer.readUtf8())
                    }
                    val json = if (get) """{"items":[]}""" else ""
                    Response
                        .Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(if (get) 200 else 204)
                        .message("synthetic")
                        .body(json.toResponseBody("application/json".toMediaType()))
                        .build()
                }.build()
        return PairedOrigin.api(client).createService(ProgressApi::class.java)
    }

    @Test
    fun bookmarkCapturesTheOffsetBeforeTyping() {
        val api = api()
        val wav =
            InstrumentationRegistry
                .getInstrumentation()
                .context.assets
                .open("tagged.wav")
                .use { it.readBytes() }
        val uri = "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
        val player = rule.runOnUiThread { ExoPlayer.Builder(rule.activity).build() }
        try {
            rule.runOnUiThread {
                val extras = Bundle().apply { putString(BOOK_ID, "book") }
                val metadata = MediaMetadata.Builder().setExtras(extras).build()
                player.setMediaItem(
                    MediaItem
                        .Builder()
                        .setMediaId("part")
                        .setMediaMetadata(metadata)
                        .setUri(uri)
                        .build(),
                    1200L,
                )
                player.prepare()
            }
            rule.waitUntil(10000) { rule.runOnUiThread { player.playbackState == Player.STATE_READY } }
            rule.setContent { BookmarkDialog(api, "book", Media3Engine(player)) {} }
            rule.waitUntil(10000) {
                rule.onAllNodes(hasText("Add a bookmark at your current position.")).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Add here").assertIsEnabled().performClick()
            rule.runOnUiThread { player.seekTo(200L) }
            rule.onNodeWithText("Label").performTextInput("Clue")
            rule.onNodeWithText("Note").performTextInput("Remember")
            // The IME animates the dialog while typing. Invoke the button without a stale hit point.
            rule.onNodeWithText("Save").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(10000) { saves.isNotEmpty() }
            rule.waitUntil(10000) {
                rule.onAllNodes(hasText("Clue ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            val body = saves.single()
            assertEquals(1, loads.get())
            assertTrue(body.contains("Remember") && body.contains("Clue"))
            rule.onNodeWithText("Clue ·", substring = true).performSemanticsAction(SemanticsActions.OnClick)
            rule.runOnIdle { assertTrue(player.currentPosition in 1190L..1210L) }
        } finally {
            rule.runOnUiThread { player.release() }
        }
    }
}
