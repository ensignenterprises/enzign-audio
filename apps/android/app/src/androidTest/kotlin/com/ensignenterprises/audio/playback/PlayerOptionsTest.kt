package com.ensignenterprises.audio.playback

import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.AudioApplication
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.apis.PlaylistsApi
import com.ensignenterprises.audio.api.models.Playlist
import com.ensignenterprises.audio.api.models.PlaylistAdd
import com.ensignenterprises.audio.api.models.PlaylistDetail
import com.ensignenterprises.audio.api.models.PlaylistList
import com.ensignenterprises.audio.api.models.TrackWaveform
import com.ensignenterprises.audio.library.LibraryText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.OffsetDateTime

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

    private fun fixtureUri(): String {
        val wav =
            InstrumentationRegistry
                .getInstrumentation()
                .context.assets
                .open("tagged.wav")
                .use { it.readBytes() }
        return "data:audio/wav;base64," + Base64.encodeToString(wav, Base64.NO_WRAP)
    }

    /** Compose compares what it remembers, so the fake answers that itself. */
    private inline fun <reified T> fake(crossinline answer: (String, List<Any?>) -> Any): T {
        val type = T::class.java
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> System.identityHashCode(proxy)
                else -> answer(method.name, args.orEmpty().toList())
            }
        } as T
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
    fun aLongTitleShrinksTheCoverInsteadOfHidingTheControls() {
        val title = List(5) { "A synthetic concerto" }.joinToString()
        val metadata = MediaMetadata.Builder().setTitle(title).build()
        val item = MediaItem.Builder().setUri("asset:///tagged.wav").setMediaMetadata(metadata)
        rule.runOnUiThread { player.setMediaItem(item.build()) }
        rule.setContent {
            // The app's own full-screen player; a default dialog is narrower than the phone.
            val fullScreen = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
            CompositionLocalProvider(LocalPlayerDialog provides fullScreen) {
                MaterialTheme {
                    val engine = rememberMedia3Engine(player)
                    val progress by engine.progress.collectAsState()
                    FullPlayer(engine, progress, emptyList(), timer) {}
                }
            }
        }
        rule.onNodeWithText(title).assertIsDisplayed()
        val screen = rule.onNode(isDialog()).getUnclippedBoundsInRoot()
        for (control in listOf(rule.onNodeWithContentDescription("Play"), rule.onNodeWithText("Sleep timer"))) {
            val bounds = control.getUnclippedBoundsInRoot()
            assertTrue("$bounds is outside $screen", bounds.bottom <= screen.bottom)
        }
    }

    @Test
    fun theControlsStayPutWhileSeekingAndBuffering() {
        var buffering by mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                val engine = rememberMedia3Engine(player)
                val progress by engine.progress.collectAsState()
                val playing =
                    progress.copy(
                        positionMs = 10_000,
                        durationMs = 60_000,
                        seekable = true,
                        commands = PlaybackCommand.entries.toSet(),
                        buffering = buffering,
                    )
                FullPlayer(engine, playing, emptyList(), timer) {}
            }
        }
        val seek = rule.onNodeWithContentDescription(LibraryText.SEEK)
        val places = { listOf(seek, rule.onNodeWithText("Sleep timer")).map { it.getUnclippedBoundsInRoot() } }
        val still = places()
        rule.onNodeWithText("left in queue", substring = true).assertIsDisplayed()
        seek.performTouchInput {
            down(center)
            moveBy(Offset(width * 0.2f, 0f))
        }
        rule.onNodeWithText("left in queue", substring = true).assertDoesNotExist()
        assertEquals(still, places())
        seek.performTouchInput { up() }
        buffering = true
        rule.onNodeWithText("Buffering…").assertIsDisplayed()
        assertEquals(still, places())
    }

    @Test
    fun addsTheSongBeingPlayedToAPlaylist() {
        val added = mutableListOf<Any?>()
        val time = OffsetDateTime.parse("2026-01-01T00:00:00Z")
        val playlist = Playlist("mix", "Synthetic mix", 0, time, time)
        val api =
            fake<PlaylistsApi> { name, args ->
                when (name) {
                    "listPlaylists" -> PlaylistList(listOf(playlist))
                    "addPlaylistItems" -> PlaylistDetail(playlist, emptyList()).also { added.addAll(args.take(2)) }
                    else -> error("Unexpected $name")
                }
            }
        rule.setContent {
            MaterialTheme {
                val engine = rememberMedia3Engine(player)
                val progress by engine.progress.collectAsState()
                FullPlayer(engine, progress, emptyList(), timer, playlists = api) {}
            }
        }
        rule.onNodeWithContentDescription("Add to playlist").performClick()
        // The next song starting must not change which one is added.
        rule.runOnUiThread { player.seekToNextMediaItem() }
        rule.onNodeWithText("Synthetic mix").performClick()
        rule.waitUntil(5000) { added.isNotEmpty() }
        assertEquals(listOf("mix", PlaylistAdd(listOf("First"))), added)
        rule.onNodeWithText("Synthetic mix").assertDoesNotExist()
    }

    @Test
    fun seeksOnTheWaveAndKeepsThePlainBarWithoutOne() {
        var measured = true
        val api =
            fake<LibraryApi> { name, _ ->
                check(name == "getTrackWaveform") { "Unexpected $name" }
                // Levels at an interval the app doesn't know count as none.
                TrackWaveform(0, if (measured) 50 else 0, List(1240) { it % 256 })
            }
        rule.runOnUiThread {
            player.setMediaItem(MediaItem.fromUri(fixtureUri()))
            player.prepare()
        }
        rule.waitUntil(5000) { rule.runOnUiThread { player.duration } > 0 }
        val length = rule.runOnUiThread { player.duration }
        var waves by mutableStateOf(SongWaves())
        rule.setContent {
            MaterialTheme {
                val engine = rememberMedia3Engine(player)
                val progress by engine.progress.collectAsState()
                FullPlayer(engine, progress, emptyList(), timer, library = api, waves = waves) {}
            }
        }
        val seek = rule.onNodeWithContentDescription(LibraryText.SEEK)
        rule.waitUntil(5000) { seek.fetchSemanticsNode().size.height >= with(rule.density) { 64.dp.roundToPx() } }
        for (place in listOf(0.75f, 0.25f)) {
            seek.performScrollTo().performTouchInput { click(Offset(width * place, centerY)) }
            rule.runOnIdle { assertEquals(place * length, player.currentPosition.toFloat(), length * 0.05f) }
        }
        measured = false
        waves = SongWaves()
        rule.waitUntil(10_000) { seek.fetchSemanticsNode().size.height < with(rule.density) { 64.dp.roundToPx() } }
        seek.performTouchInput { click(Offset(width * 0.5f, centerY)) }
        rule.runOnIdle { assertEquals(0.5f * length, player.currentPosition.toFloat(), length * 0.05f) }
    }

    @Test
    fun chapterTimerStopsAtAnEmbeddedBoundary() {
        val uri = fixtureUri()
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
