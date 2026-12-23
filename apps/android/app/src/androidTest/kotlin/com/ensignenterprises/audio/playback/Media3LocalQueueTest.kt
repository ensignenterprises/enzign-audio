package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.AndroidPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class Media3LocalQueueTest {
    @Test
    fun nativeQueueRestoresTheSelectedDuplicateAndShuffleWithoutPreparingOrPlaying() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val backing = context.getSharedPreferences("test-media3-local-queue", 0)
        backing.edit().clear().apply()
        val preferences = AndroidPreferences(backing)
        val tracks =
            listOf("first", "second", "first").map { id ->
                LibraryTrack(id, "/fixture.wav", id, 80_000, "wav", false, emptyList())
                    .musicEntry(PairedOrigin)
                    .media3Item()
            }

        instrumentation.runOnMainSync {
            val player = ExoPlayer.Builder(context).build()
            try {
                val queue = Media3LocalQueue(player, preferences)
                player.addListener(queue)
                val resolved = tracks.map { it.buildUpon().setUri(it.requestMetadata.mediaUri).build() }
                player.setMediaItems(resolved, 2, 12_000)
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(intArrayOf(0, 2, 1), 10))
                player.shuffleModeEnabled = true
                player.repeatMode = Player.REPEAT_MODE_ALL
                queue.save()
            } finally {
                player.release()
            }

            val reopened = ExoPlayer.Builder(context).build()
            try {
                val queue = Media3LocalQueue(reopened, preferences)
                queue.restore()
                assertFalse(reopened.playWhenReady)
                assertEquals(Player.STATE_IDLE, reopened.playbackState)
                assertEquals(2, reopened.currentMediaItemIndex)
                assertEquals(12_000L, reopened.currentPosition)
                assertEquals(Player.REPEAT_MODE_ALL, reopened.repeatMode)
                assertTrue(reopened.shuffleModeEnabled)
                assertEquals(listOf(0, 2, 1), reopened.currentTimeline.shuffledIndices())
                assertEquals(1, reopened.nextMediaItemIndex)
            } finally {
                reopened.release()
            }
        }
    }

    @Test
    fun aSongThatBecomesAStoryLeavesTheSavedMusic() {
        assertEquals(listOf("first", "last"), musicAfterMoving(listOf("first", "tape", "last")))
        assertEquals("Its own queue is gone", null, musicAfterMoving(listOf("tape")))
    }

    /** Removes the tape and plays it as a story at once, as moving it from the player does. */
    private fun musicAfterMoving(ids: List<String>): List<String>? {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val backing = context.getSharedPreferences("test-media3-moved-song", 0)
        backing.edit().clear().commit()
        val preferences = AndroidPreferences(backing)
        val tracks = ids.map { LibraryTrack(it, "/fixture.wav", it, 80_000, "wav", false, emptyList()) }
        val tape = tracks.first { it.id == "tape" }
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context).build()
            player.addListener(Media3LocalQueue(player, preferences))
            player.setMediaItems(tracks.map { it.musicEntry(PairedOrigin).resolved() }, ids.indexOf("tape"), 12_000)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            player.removeMediaItem(player.currentMediaItemIndex)
            player.setMediaItems(listOf(tape.bookEntry(PairedOrigin, "story", "Tape", null).resolved()), 0, 12_000)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { player.release() }
        val store = LocalQueueStore(preferences)
        val story = store.queue(QueueKind.SPOKEN)
        assertEquals(listOf("tape"), story?.tracks?.map { it.track.id })
        return store.queue(QueueKind.MUSIC)?.tracks?.map { it.track.id }
    }

    private fun QueueEntry.resolved() = media3Item().let { it.buildUpon().setUri(it.requestMetadata.mediaUri).build() }
}
