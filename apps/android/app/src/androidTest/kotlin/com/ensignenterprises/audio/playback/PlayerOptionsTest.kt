package com.ensignenterprises.audio.playback

import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.AudioApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class PlayerOptionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var player: ExoPlayer
    private lateinit var timer: SleepTimer

    @Before
    fun setup() {
        rule.runOnUiThread {
            player = ExoPlayer.Builder(rule.activity).build()
            timer = (rule.activity.application as AudioApplication).sleepTimer
            timer.attach(player)
            player.setMediaItems(
                listOf("First", "Second").map { title ->
                    MediaItem
                        .Builder()
                        .setMediaId(title)
                        .setUri("asset:///tagged.wav")
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                        .build()
                },
            )
        }
    }

    @After
    fun close() {
        rule.runOnUiThread {
            timer.attach(null)
            player.release()
        }
    }

    @Test
    fun editsMusicAndSetsAndCancelsSleep() {
        rule.setContent {
            MaterialTheme {
                val engine = rememberMedia3Engine(player)
                val progress by engine.progress.collectAsState()
                val cues = progress.timeline.playbackCues(false, false)
                FullPlayer(engine, progress, cues, timer) {}
            }
        }
        rule.onNodeWithText("Repeat off").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode) }
        rule.onNodeWithText("Repeat all").performClick()
        rule.runOnIdle { assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode) }
        rule.onNodeWithText("Repeat one").performClick()
        rule.onNodeWithText("Sleep timer").performScrollTo().performClick()
        rule.onNodeWithText("End of track").performClick()
        rule.runOnIdle { assertEquals(true, player.pauseAtEndOfMediaItems) }
        rule.onNodeWithText("Track end").performClick()
        rule.onNodeWithText("Cancel timer").performClick()
        rule.runOnIdle { assertFalse(player.pauseAtEndOfMediaItems) }
        rule.onNodeWithContentDescription("Queue").performClick()
        rule.onNodeWithContentDescription("Edit Second").performClick()
        rule.onNodeWithText("Move up").performClick()
        rule.runOnIdle { assertEquals("Second", player.getMediaItemAt(0).mediaId) }
        rule.onNodeWithContentDescription("Edit Second").performClick()
        rule.onNodeWithText("Remove from queue").performClick()
        rule.runOnIdle { assertEquals(1, player.mediaItemCount) }
    }

    @Test
    fun chapterTimerStopsAtAnEmbeddedBoundary() {
        val wav =
            InstrumentationRegistry
                .getInstrumentation()
                .context.assets
                .open("tagged.wav")
                .use { it.readBytes() }
        val uri = "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
        rule.runOnUiThread {
            val extras = Bundle().apply { putLongArray(CHAPTER_STARTS, longArrayOf(0, 250, 1000)) }
            val metadata = MediaMetadata.Builder().setExtras(extras).build()
            val item =
                MediaItem
                    .Builder()
                    .setUri(uri)
                    .setMediaMetadata(metadata)
                    .build()
            player.setMediaItem(item)
            player.volume = 0f
            timer.endOfChapter(book = true)
            player.seekTo(500)
            player.prepare()
            player.play()
        }
        rule.waitUntil(5000) { timer.label == null }
        rule.runOnIdle {
            assertFalse(player.playWhenReady)
            assertEquals(true, player.currentPosition in 1000L..1800L)
            assertFalse(player.pauseAtEndOfMediaItems)
        }
    }

    @Test
    fun onlyTheCleanedVersionOfAFileKeepsTheSleepTimer() {
        val file = MediaItem.Builder().setMediaId("First").setUri("asset:///tagged.wav")
        val cleaned = MediaItem.Builder().setMediaId("First").setUri("asset:///tagged.wav?voice=clean")
        rule.runOnUiThread {
            player.setMediaItem(file.build())
            timer.endOfChapter(book = false)
            player.setMediaItem(cleaned.build(), 500)
        }
        rule.runOnIdle {
            assertEquals("Track end", timer.label)
            assertEquals(true, player.pauseAtEndOfMediaItems)
        }
        // Another chapter of the same file replaces the queue as well.
        rule.runOnUiThread { player.setMediaItem(cleaned.build(), 900) }
        rule.runOnIdle { assertNull(timer.label) }
    }

    @Test
    fun deadlinePausesPlaybackWithoutAPlayerScreen() {
        var time = 0L
        rule.runOnUiThread {
            timer.attach(null)
            timer = SleepTimer { time }
            timer.attach(player)
            player.playWhenReady = true
            timer.minutes(5)
            time = 300_000L
        }
        rule.waitUntil(5000) { timer.label == null }
        rule.runOnIdle {
            assertNull(timer.label)
            assertFalse(player.playWhenReady)
        }
    }
}
