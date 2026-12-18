package com.ensignenterprises.audio.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline

internal fun Timeline.sharedTimeline(): PlaybackTimeline {
    val window = Timeline.Window()
    val items = List(windowCount) { getWindow(it, window).mediaItem.playbackItem() }
    return PlaybackTimeline(items, shuffledIndices())
}

internal fun Timeline.shuffledIndices(): List<Int> =
    buildList {
        var index = getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET) {
            add(index)
            index = getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
    }

internal fun MediaItem.playbackItem(): PlaybackItem {
    val artwork = mediaMetadata.extras
    val titles = artwork?.getStringArrayList(CHAPTER_TITLES)
    val chapters =
        artwork
            ?.getLongArray(CHAPTER_STARTS)
            ?.mapIndexed { index, start ->
                PlaybackChapter(start, titles?.getOrNull(index).orEmpty())
            }.orEmpty()
    return PlaybackItem(
        id = mediaId,
        durationMs = catalogDurationMs,
        storyResume = storyResume(fromBook = null),
        title = mediaMetadata.title?.toString().orEmpty(),
        artist = mediaMetadata.artist?.toString(),
        collection = mediaMetadata.albumTitle?.toString(),
        albumId = artwork?.getString(ALBUM_ID),
        artistId = artwork?.getString(ARTIST_ID),
        bookId = artwork?.getString(BOOK_ID),
        chapters = chapters,
        music = mediaMetadata.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC,
    )
}

internal fun Timeline.playbackCues(
    book: Boolean,
    shuffle: Boolean,
): List<PlaybackCue> = sharedTimeline().playbackCues(book, shuffle)
