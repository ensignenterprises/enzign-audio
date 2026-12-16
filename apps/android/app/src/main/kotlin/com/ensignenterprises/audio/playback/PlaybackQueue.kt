package com.ensignenterprises.audio.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaybackQueue
import com.ensignenterprises.audio.api.models.QueueSnapshot
import com.ensignenterprises.audio.connection.PairedOrigin

internal fun Player.playAlbum(
    detail: LibraryAlbumDetail,
    index: Int,
    server: PairedOrigin,
    shuffle: Boolean = false,
) {
    val album = detail.album
    val items =
        detail.tracks.map { track ->
            track.queueItem(server) {
                setArtist(track.artist ?: album.artist)
                setAlbumTitle(album.title)
                setAlbumArtist(album.artist)
                setExtras(musicExtras(album.id, track.gainDb))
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

/** Plays a playlist's tracks from index, shuffled when asked. */
internal fun Player.playTracks(
    tracks: List<LibraryTrack>,
    index: Int,
    server: PairedOrigin,
    shuffle: Boolean = false,
) {
    require(index in tracks.indices)
    val items = tracks.map { it.musicItem(server) }
    if (playbackParameters.speed != 1f && isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
        setPlaybackSpeed(1f)
    }
    if (isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) shuffleModeEnabled = shuffle
    setMediaItems(items, index, C.TIME_UNSET)
    prepare()
    play()
}

private fun LibraryTrack.musicItem(server: PairedOrigin): MediaItem =
    queueItem(server) {
        setArtist(this@musicItem.artist)
        setAlbumTitle(collection)
        setExtras(musicExtras(albumId, gainDb))
        setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    }

internal fun Player.enqueueMusic(
    track: LibraryTrack,
    next: Boolean,
) {
    require(currentMediaItem?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC)
    require(isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))
    val item = track.musicItem(PairedOrigin)
    if (shuffleModeEnabled) shuffleModeEnabled = false
    if (next) {
        addMediaItem(currentMediaItemIndex + 1, item)
    } else {
        addMediaItem(item)
    }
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
    if (isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) repeatMode = Player.REPEAT_MODE_OFF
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
                .setMediaUri(playbackUri(server))
                .build(),
        ).build()

private fun LibraryTrack.playbackUri(server: PairedOrigin): Uri {
    val original = server.mediaUrl(mediaUrl)
    val selected =
        if (codec == "alac" || codec.startsWith("wma")) {
            original.newBuilder().setQueryParameter("formats", AAC_FORMAT).build()
        } else {
            original
        }
    return Uri.parse(selected.toString())
}

internal const val AAC_FORMAT = "mp4:aac"

// Keep one item per file so Android's media session can retain the file-relative resume point.
private fun LibraryTrack.chapterExtras(bookId: String): Bundle {
    val ordered = chapters.sortedBy { it.startMs }.distinctBy { it.startMs }
    return Bundle().apply {
        putString(BOOK_ID, bookId)
        putLongArray(CHAPTER_STARTS, ordered.map { it.startMs }.toLongArray())
        putStringArrayList(CHAPTER_TITLES, ArrayList(ordered.map { it.title }))
    }
}

internal const val CHAPTER_STARTS = "com.ensignenterprises.audio.chapterStarts"
internal const val CHAPTER_TITLES = "com.ensignenterprises.audio.chapterTitles"

internal const val MAX_SAVED_TRACKS = 500

internal fun Player.snapshotQueue(): QueueSnapshot {
    require(mediaItemCount in 1..MAX_SAVED_TRACKS)
    val order = currentTimeline.playbackCues(book = false, shuffle = shuffleModeEnabled)
    val mode =
        when (repeatMode) {
            Player.REPEAT_MODE_ONE -> QueueSnapshot.RepeatMode.one
            Player.REPEAT_MODE_ALL -> QueueSnapshot.RepeatMode.all
            else -> QueueSnapshot.RepeatMode.off
        }
    return QueueSnapshot(
        trackIds = order.map { getMediaItemAt(it.mediaItemIndex).mediaId },
        index = order.indexOfFirst { it.mediaItemIndex == currentMediaItemIndex },
        positionMs = currentPosition.coerceAtLeast(0),
        playbackRate = playbackParameters.speed,
        repeatMode = mode,
        bookId = currentMediaItem?.mediaMetadata?.extras?.getString(BOOK_ID),
    )
}

internal fun Player.resumeQueue(queue: PlaybackQueue) {
    val q = queue.snapshot
    require(q.index in queue.tracks.indices && q.trackIds == queue.tracks.map { it.id })
    require(q.playbackRate in MIN_RATE..MAX_RATE && q.positionMs >= 0)
    val book = q.bookId
    val items =
        queue.tracks.map { track ->
            if (book == null) {
                track.musicItem(PairedOrigin)
            } else {
                require(track.bookId == book)
                track.queueItem(PairedOrigin) {
                    setArtist(track.artist)
                    setAlbumTitle(track.collection)
                    setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                    setExtras(track.chapterExtras(book))
                }
            }
        }
    shuffleModeEnabled = false
    repeatMode =
        when (q.repeatMode) {
            QueueSnapshot.RepeatMode.one -> Player.REPEAT_MODE_ONE
            QueueSnapshot.RepeatMode.all -> Player.REPEAT_MODE_ALL
            QueueSnapshot.RepeatMode.off -> Player.REPEAT_MODE_OFF
        }
    setPlaybackSpeed(q.playbackRate)
    setMediaItems(items, q.index, q.positionMs)
    prepare()
    play()
}

private const val MIN_RATE = 0.25f
private const val MAX_RATE = 4f

internal const val ALBUM_ID = "com.ensignenterprises.audio.albumId"
