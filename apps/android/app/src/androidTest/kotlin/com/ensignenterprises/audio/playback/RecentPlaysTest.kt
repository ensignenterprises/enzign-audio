package com.ensignenterprises.audio.playback

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.progress.PlayLog
import com.ensignenterprises.audio.progress.plays
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

@OptIn(UnstableApi::class)
class RecentPlaysTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun songsFromSeveralAlbumsAreRecordedAsTheyPlay() {
        assertEquals(listOf("track/second", "track/first"), played("first" to "a", "second" to "b"))
    }

    @Test
    fun aWholeAlbumIsRecordedOnce() {
        assertEquals(listOf("album/a"), played("first" to "a", "second" to "a"))
    }

    /** Plays each (song, album) to its end and returns what recents would show, newest first. */
    private fun played(vararg songs: Pair<String, String>): List<String> {
        val context = instrumentation.targetContext
        val backing = context.getSharedPreferences("test-recent-plays", 0)
        backing.edit().clear().commit()
        val preferences = AndroidPreferences(backing)
        val audio = File(context.cacheDir, "recent-plays.wav")
        instrumentation.context.assets.open("tagged.wav").use { input ->
            audio.outputStream().use { input.copyTo(it) }
        }
        val items =
            songs.map { (id, album) ->
                LibraryTrack(id, "/fixture.wav", id, 1_000, "wav", false, emptyList())
                    .copy(collection = album, albumId = album)
                    .musicEntry(PairedOrigin)
                    .media3Item()
                    .buildUpon()
                    .setUri(Uri.fromFile(audio))
                    .build()
            }
        lateinit var player: ExoPlayer
        instrumentation.runOnMainSync {
            player = ExoPlayer.Builder(context).build()
            player.addListener(RecentPlays(PlayLog(preferences)))
            player.setMediaItems(items)
            player.prepare()
            assertEquals("Nothing is heard yet", emptyList<Any>(), preferences.plays())
            player.play()
        }
        try {
            val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
            var last = 0
            while (last < items.lastIndex || preferences.plays().isEmpty()) {
                check(SystemClock.elapsedRealtime() < deadline) { "The songs never played" }
                SystemClock.sleep(50)
                instrumentation.runOnMainSync { last = player.currentMediaItemIndex }
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(500)
            return preferences.plays().map { it.entry.key }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            audio.delete()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
