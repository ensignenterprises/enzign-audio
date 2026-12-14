package com.ensignenterprises.audio.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin

internal fun Player.playAlbum(
    detail: LibraryAlbumDetail,
    index: Int,
    server: PairedOrigin,
) {
    val album = detail.album
    val items =
        detail.tracks.map { track ->
            track.queueItem(server) {
                setArtist(track.artist ?: album.artist)
                setAlbumTitle(album.title)
                setAlbumArtist(album.artist)
                setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            }
        }
    if (playbackParameters.speed != 1f && isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
        setPlaybackSpeed(1f)
    }
    setMediaItems(items, index, C.TIME_UNSET)
    prepare()
    play()
}

/** Plays a playlist's tracks from index, shuffled when asked. */
internal fun Player.playTracks(
    tracks: List<LibraryTrack>,
    index: Int,
    server: PinnedServer,
    shuffle: Boolean = false,
) {
    require(index in tracks.indices)
    val items =
        tracks.map { track ->
            track.queueItem(server) {
                setArtist(track.artist)
                setAlbumTitle(track.collection)
                setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            }
        }
    if (playbackParameters.speed != 1f && isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
        setPlaybackSpeed(1f)
    }
    if (isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) shuffleModeEnabled = shuffle
    setMediaItems(items, index, C.TIME_UNSET)
    prepare()
    play()
}

internal fun Player.playBook(
    detail: LibraryBookDetail,
    index: Int,
    server: PairedOrigin,
    positionMs: Long = 0L,
) {
    require(index in detail.parts.indices)
    val book = detail.book
    val items =
        detail.parts.map { part ->
            part.queueItem(server) {
                setArtist(part.artist ?: book.artist)
                setAlbumTitle(book.title)
                setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                setExtras(part.chapterExtras(book.id))
            }
        }
    if (shuffleModeEnabled && isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) {
        shuffleModeEnabled = false
    }
    setMediaItems(items, index, positionMs.coerceAtLeast(0))
    prepare()
    play()
}

private fun LibraryTrack.queueItem(
    server: PairedOrigin,
    metadata: MediaMetadata.Builder.() -> Unit,
): MediaItem =
    MediaItem
        .Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata
                .Builder()
                .setTitle(title)
                .setIsPlayable(true)
                .apply(metadata)
                .build(),
        ).setRequestMetadata(
            MediaItem.RequestMetadata
                .Builder()
                .setMediaUri(Uri.parse(server.mediaUrl(mediaUrl).toString()))
                .build(),
        ).build()

// Keep one item per file so Android's media session can retain the file-relative resume point.
private fun LibraryTrack.chapterExtras(bookId: String): Bundle {
    val ordered = chapters.sortedBy { it.startMs }.distinctBy { it.startMs }
    return Bundle().apply {
        putString(BOOK_ID, bookId)
        putLongArray(CHAPTER_STARTS, ordered.map { it.startMs }.toLongArray())
        putStringArrayList(CHAPTER_TITLES, ArrayList(ordered.map { it.title }))
    }
}

internal data class PlaybackCue(
    val mediaItemIndex: Int,
    val title: String,
    val positionMs: Long = 0,
)

internal fun Timeline.playbackCues(
    book: Boolean,
    shuffle: Boolean,
): List<PlaybackCue> =
    buildList {
        val window = Timeline.Window()
        var index = getFirstWindowIndex(shuffle)
        while (index != C.INDEX_UNSET) {
            val metadata = getWindow(index, window).mediaItem.mediaMetadata
            val title = metadata.title?.toString().orEmpty()
            val starts = if (book) metadata.extras?.getLongArray(CHAPTER_STARTS) else null
            val titles = if (book) metadata.extras?.getStringArrayList(CHAPTER_TITLES) else null
            if (starts == null || starts.firstOrNull() != 0L) add(PlaybackCue(index, title))
            starts?.forEachIndexed { chapter, start ->
                val chapterTitle = titles?.getOrNull(chapter)?.ifBlank { title } ?: title
                add(PlaybackCue(index, chapterTitle, start))
            }
            index = getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
    }

internal fun List<PlaybackCue>.currentCueIndex(
    mediaItemIndex: Int,
    positionMs: Long,
): Int = indexOfLast { it.mediaItemIndex == mediaItemIndex && it.positionMs <= positionMs }

private const val CHAPTER_STARTS = "com.ensignenterprises.audio.chapterStarts"
private const val CHAPTER_TITLES = "com.ensignenterprises.audio.chapterTitles"
