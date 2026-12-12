package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryChapter
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PinnedServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

@OptIn(UnstableApi::class)
class PlaybackQueueTest {
    private val server =
        PinnedServer(
            address = "https://127.0.0.1:8443",
            pin = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32)),
        )

    @Test
    fun bookResumesAtPartOffsetAndKeepsChaptersAfterMediaSessionSerialization() =
        withPlayer { player ->
            val first =
                track("first", "First part").copy(
                    chapters =
                        listOf(
                            LibraryChapter("Chapter two", 20_000, 40_000),
                            LibraryChapter("Chapter one", 0, 20_000),
                        ),
                )
            val second = track("second", "Second part")
            val book =
                LibraryBookDetail(
                    book = LibraryBook("book", "Test book", 2, 80_000, false, "Test author"),
                    parts = listOf(first, second),
                )

            player.shuffleModeEnabled = true
            player.playBook(book, index = 1, server = server, positionMs = 12_000)
            assertEquals(listOf("first", "second"), player.items.map { it.mediaId })
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(12_000L, player.currentPosition)
            assertFalse(player.shuffleModeEnabled)
            assertTrue(player.prepared)
            assertTrue(player.playRequested)

            val item = player.items.first()
            assertEquals("https://127.0.0.1:8443/api/v1/media/first", item.requestMetadata.mediaUri.toString())
            assertEquals("Test book", item.mediaMetadata.albumTitle)
            assertEquals("book", item.mediaMetadata.extras?.getString(BOOK_ID))
            assertEquals("Test author", item.mediaMetadata.artist)
            assertEquals(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER, item.mediaMetadata.mediaType)

            val cues = player.currentTimeline.playbackCues(book = true, shuffle = false)
            assertEquals(
                listOf(
                    PlaybackCue(0, "Chapter one"),
                    PlaybackCue(0, "Chapter two", 20_000),
                    PlaybackCue(1, "Second part"),
                ),
                cues,
            )
            assertEquals(0, cues.currentCueIndex(mediaItemIndex = 0, positionMs = 19_999))
            assertEquals(1, cues.currentCueIndex(mediaItemIndex = 0, positionMs = 20_000))
            assertEquals(2, cues.currentCueIndex(mediaItemIndex = 1, positionMs = 12_000))

            player.seekToCue(cues[1], player.currentMediaItemIndex)
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals(20_000L, player.currentPosition)
            player.seekToCue(cues[0], player.currentMediaItemIndex)
            assertEquals(0L, player.currentPosition)
        }

    @Test
    fun albumQueuesTracksInOrderAndReturnsToMusicSpeed() =
        withPlayer { player ->
            val album =
                LibraryAlbumDetail(
                    album = LibraryAlbum("album", "Test album", 2, false, "Album artist"),
                    tracks =
                        listOf(
                            track("one", "First track"),
                            track("two", "Second track").copy(artist = "Track artist"),
                        ),
                )

            player.setPlaybackSpeed(1.5f)
            player.playAlbum(album, index = 1, server = server)
            assertEquals(listOf("one", "two"), player.items.map { it.mediaId })
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(C.TIME_UNSET, player.requestedPositionMs)
            assertEquals(1f, player.playbackParameters.speed, 0f)
            assertEquals(
                "Test album",
                player.items
                    .first()
                    .mediaMetadata.albumTitle,
            )
            assertEquals(
                "Album artist",
                player.items
                    .first()
                    .mediaMetadata.albumArtist,
            )
            assertEquals(
                "Album artist",
                player.items
                    .first()
                    .mediaMetadata.artist,
            )
            assertEquals(
                "Track artist",
                player.items
                    .last()
                    .mediaMetadata.artist,
            )
        }

    @Test
    fun serviceSavesLastSeekWithoutAnActivity() =
        withPlayer { player ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val prefs = context.getSharedPreferences("test-book-positions", 0)
            prefs.edit().clear().apply()
            val positions = BookPositions(prefs)
            val book = LibraryBookDetail(LibraryBook("work", "Test", 1, 40000L, false), listOf(track("part", "One")))
            player.playBook(book, 0, server)
            player.seekTo(12_000)
            positions.detach(player)
            assertEquals("part", prefs.getString("part/book/work", null))
            assertEquals(12_000L, prefs.getLong("position/book/work", 0))
        }

    private fun withPlayer(test: (RecordingPlayer) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val engine = ExoPlayer.Builder(instrumentation.targetContext).build()
            try {
                test(RecordingPlayer(engine))
            } finally {
                engine.release()
            }
        }
    }

    private class RecordingPlayer(
        engine: ExoPlayer,
    ) : ForwardingPlayer(engine) {
        var items: List<MediaItem> = emptyList()
        var requestedPositionMs: Long? = null
        var prepared = false
        var playRequested = false

        override fun setMediaItems(
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
            items = mediaItems
            requestedPositionMs = startPositionMs
            val resolved =
                mediaItems.map { item ->
                    MediaItem
                        .fromBundle(item.toBundle())
                        .buildUpon()
                        .setUri(item.requestMetadata.mediaUri)
                        .build()
                }
            super.setMediaItems(resolved, startIndex, startPositionMs)
        }

        override fun prepare() {
            prepared = true
        }

        override fun play() {
            playRequested = true
        }
    }

    private fun track(
        id: String,
        title: String,
    ): LibraryTrack =
        LibraryTrack(
            id = id,
            mediaUrl = "/api/v1/media/$id",
            title = title,
            durationMs = 40_000,
            codec = "mp3",
            hasCover = false,
            chapters = emptyList(),
        )
}
