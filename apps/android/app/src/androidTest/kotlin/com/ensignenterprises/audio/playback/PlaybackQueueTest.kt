package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.ensignenterprises.audio.api.models.LibraryAlbum
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryChapter
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaybackQueue
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.AndroidPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.devicePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PlaybackQueueTest {
    private val server = PairedOrigin

    @Test
    fun requestsAacAndPreparesOnlyWhatComesNext() =
        withPlayer { player ->
            val tracks = listOf("mp3", "alac", "wmav2", "flac", "opus").map { track(it, it).copy(codec = it) }
            Media3Engine(player).playTracks(tracks, 0, server)
            assertEquals(
                listOf(null, "mp4:aac", "mp4:aac", null, null),
                player.items.map { it.requestMetadata.mediaUri?.getQueryParameter("formats") },
            )
            val requests = mutableListOf<String>()
            var saves = false
            val listener = NextTrackHint({ saves }, { "/wmav2" in it }) { requests.addAll(it) }
            listener.update(player)
            listener.update(player)
            player.seekTo(1, 0)
            listener.update(player)
            assertEquals(listOf("alac"), requests)
            // Away from home the server needs time for the smaller copies, also of what plays as it is.
            saves = true
            listener.update(player)
            listener.update(player)
            assertEquals(listOf("alac", "flac"), requests)
            // The one that is still to come is asked for again, in case the server never got to it.
            player.seekTo(2, 0)
            listener.update(player)
            player.seekTo(4, 0)
            listener.update(player)
            assertEquals(listOf("alac", "flac", "flac", "opus"), requests)
        }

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
            Media3Engine(player).playBook(book, index = 1, server = server, positionMs = 12_000)
            assertEquals(listOf("first", "second"), player.items.map { it.mediaId })
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(12_000L, player.currentPosition)
            assertFalse(player.shuffleModeEnabled)
            assertTrue(player.prepared)
            assertTrue(player.playRequested)

            val item = player.items.first()
            assertEquals("https://paired-server.invalid/api/v1/media/first", item.requestMetadata.mediaUri.toString())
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

            Media3Engine(player).seekToCue(cues[1], player.currentMediaItemIndex)
            assertEquals(0, player.currentMediaItemIndex)
            assertEquals(20_000L, player.currentPosition)
            Media3Engine(player).seekToCue(cues[0], player.currentMediaItemIndex)
            assertEquals(0L, player.currentPosition)
        }

    @Test
    fun aCleanedStoryReopensInPlaceAndTheSavedQueueRemembersIt() =
        withPlayer { player ->
            val part = track("part", "Part")
            val book = LibraryBookDetail(LibraryBook("book", "Test book", 1, 60_000, false), listOf(part))
            Media3Engine(player).playBook(book, 0, server)
            val item = player.items.single()
            val clean = server.mediaUrl("/api/v1/media/part?voice=clean")

            val changed = item.withMediaUrl(clean)
            assertEquals(clean.toString(), changed.localConfiguration?.uri.toString())
            assertEquals("/api/v1/media/part?voice=clean", changed.localTrack()?.track?.mediaUrl)
            assertEquals("book", changed.bookId)
            assertEquals(item.mediaMetadata, changed.mediaMetadata)

            Media3Engine(player).reload(12_000)
            assertEquals(listOf("part"), player.items.map { it.mediaId })
            assertEquals(12_000L, player.currentPosition)
            assertTrue(player.prepared)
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
            Media3Engine(player).playAlbum(album, index = 1, server = server)
            assertEquals(listOf("one", "two"), player.items.map { it.mediaId })
            assertEquals(1, player.currentMediaItemIndex)
            assertEquals(C.TIME_UNSET, player.requestedPositionMs)
            assertEquals(1.5f, player.speedBeforeReplacement, 0f)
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
            val positions = BookPositions(AndroidPreferences(prefs), player)
            val book = LibraryBookDetail(LibraryBook("work", "Test", 1, 40000L, false), listOf(track("part", "One")))
            Media3Engine(player).playBook(book, 0, server)
            player.seekTo(12_000)
            positions.detach(player)
            assertEquals("part", prefs.getString("part/book/work", null))
            assertEquals(12_000L, prefs.getLong("position/book/work", 0))
        }

    @Test
    fun automaticStoryTransitionSeeksBeforeSavingTheDestination() =
        withPlayer { player ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val preferences = AndroidPreferences(context.getSharedPreferences("test-story-transition", 0))
            val positions = BookPositions(preferences, player)
            val first = LibraryBookDetail(LibraryBook("first", "First", 1, 40_000, false), listOf(track("one", "One")))
            val nextParts = listOf(track("two", "Two"), track("three", "Three"))
            val next = LibraryBookDetail(LibraryBook("next", "Next", 2, 80_000, false), nextParts)
            val stories = listOf(first, next)
            val saved = BookPosition("next", "three", 30_000, 100)
            Media3Engine(player).loadQueue(storyFolderQueue(stories, 0, mapOf("next" to saved)))

            player.seekTo(1, 0)
            val unset = C.INDEX_UNSET
            val before = Player.PositionInfo(null, 0, player.items[0], null, 0, 40_000, 40_000, unset, unset)
            val after = Player.PositionInfo(null, 1, player.items[1], null, 1, 0, 0, unset, unset)
            positions.onPositionDiscontinuity(before, after, Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_POSITION_DISCONTINUITY).build())
            positions.onEvents(player, events)

            assertTrue(requireNotNull(preferences.devicePosition("first")).finished)
            val resumed = requireNotNull(preferences.devicePosition("next"))
            assertEquals("three", resumed.partId)
            assertEquals(30_000L, resumed.positionMs)
        }

    @Test
    fun freshShufflePlaysTheChosenTrackAndEveryOtherTrackWithRepeatOff() =
        withPlayer { player ->
            val tracks = listOf("a", "b", "c", "d").map { track(it, it) }
            Media3Engine(player).playTracks(tracks, 2, server, shuffle = true)
            assertEquals(0, player.currentMediaItemIndex)
            val played =
                buildList {
                    add(player.currentMediaItem?.mediaId)
                    repeat(tracks.size - 1) {
                        assertTrue(player.hasNextMediaItem())
                        player.seekToNextMediaItem()
                        add(player.currentMediaItem?.mediaId)
                    }
                }
            assertFalse(player.hasNextMediaItem())
            assertEquals("c", played.first())
            assertEquals(tracks.size, played.size)
            assertEquals(tracks.map { it.id }.toSet(), played.toSet())
            assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
        }

    @Test
    fun handoffKeepsShuffledOrderPositionAndRepeat() =
        withPlayer { player ->
            val tracks = listOf(track("one", "First"), track("two", "Second"), track("one", "First"))
            Media3Engine(player).playTracks(tracks, 1, server, shuffle = true)
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.seekTo(1234)
            val snapshot = Media3Engine(player).snapshotQueue()
            assertEquals("two", snapshot.trackIds[snapshot.index])
            val ordered = snapshot.trackIds.map { id -> tracks.first { it.id == id } }
            player.clearMediaItems()
            player.repeatMode = Player.REPEAT_MODE_OFF
            Media3Engine(player).resumeQueue(PlaybackQueue(snapshot, ordered))
            assertEquals(snapshot.trackIds, player.items.map { it.mediaId })
            assertEquals(snapshot.index, player.currentMediaItemIndex)
            assertEquals(1234L, player.currentPosition)
            assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
            assertFalse(player.shuffleModeEnabled)
        }

    @Test
    fun insertNextAndAppendPreserveTheCurrentTrack() =
        withPlayer { player ->
            Media3Engine(player).playTracks(listOf(track("a", "A"), track("b", "B")), 0, server, shuffle = true)
            player.seekTo(777)
            Media3Engine(player).enqueueMusic(track("c", "C"), next = true)
            assertFalse(player.shuffleModeEnabled)
            player.shuffleModeEnabled = true
            Media3Engine(player).enqueueMusic(track("d", "D"), next = false)
            assertFalse(player.shuffleModeEnabled)
            assertEquals(listOf("a", "c", "b", "d"), Media3Engine(player).snapshotQueue().trackIds)
            assertEquals("a", player.currentMediaItem?.mediaId)
            assertEquals(777L, player.currentPosition)
        }

    @Test
    fun levelIsAppliedOnceAndClearsOnUnmeasuredSongs() =
        withPlayer { player ->
            player.volume = 0.8f
            player.addListener(TrackLevel(player))
            val loud = track("loud", "Loud").copy(gainDb = -6.0, albumId = "album")
            val plain = track("plain", "Unmeasured")
            Media3Engine(player).playTracks(listOf(loud, loud.copy(id = "other"), plain), 0, server, shuffle = false)
            assertEquals(0.401f, player.volume, 0.002f)
            val metadata = requireNotNull(player.currentMediaItem).mediaMetadata
            assertEquals("album", metadata.extras?.getString(ALBUM_ID))
            player.seekTo(1, 0L)
            assertEquals(0.401f, player.volume, 0.002f)
            player.seekTo(2, 0L)
            assertEquals(0.8f, player.volume, 0.001f)
            player.volume = 0f
            player.seekTo(0, 0L)
            assertEquals(0f, player.volume, 0f)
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
        var speedBeforeReplacement = 1f
        var prepared = false
        var playRequested = false

        override fun setMediaItems(
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ) {
            speedBeforeReplacement = playbackParameters.speed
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

        override fun addMediaItem(
            index: Int,
            mediaItem: MediaItem,
        ) {
            super.addMediaItem(index, mediaItem.buildUpon().setUri(mediaItem.requestMetadata.mediaUri).build())
        }

        override fun addMediaItem(mediaItem: MediaItem) = addMediaItem(mediaItemCount, mediaItem)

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
