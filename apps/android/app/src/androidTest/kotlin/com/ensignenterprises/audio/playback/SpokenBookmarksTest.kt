package com.ensignenterprises.audio.playback

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.exoplayer.ExoPlayer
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

class SpokenBookmarksTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val saves = CopyOnWriteArrayList<String>()

    private fun api(): ProgressApi {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val get = request.method == "GET"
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
                        .setUri("asset:///tagged.wav")
                        .build(),
                    4200L,
                )
            }
            rule.setContent { BookmarkDialog(api, "book", player) {} }
            rule.waitUntil(10000) {
                rule.onAllNodes(hasText("Add a bookmark at your current position.")).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Add here").assertIsEnabled().performClick()
            rule.runOnUiThread { player.seekTo(9000L) }
            rule.onNodeWithText("Label").performTextInput("Clue")
            rule.onNodeWithText("Note").performTextInput("Remember")
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(10000) {
                rule.onAllNodes(hasText("Clue ·", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            val body = saves.single()
            assertTrue(body.contains("Remember") && body.contains("Clue"))
            rule.onNodeWithText("Clue ·", substring = true).performClick()
            rule.runOnIdle { assertEquals(4200L, player.currentPosition) }
        } finally {
            rule.runOnUiThread { player.release() }
        }
    }
}
