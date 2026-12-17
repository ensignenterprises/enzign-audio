package com.ensignenterprises.audio.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

internal fun QueueEntry.media3Item(): MediaItem {
    val url =
        if (track.codec == "alac" || track.codec.startsWith("wma")) {
            url.newBuilder().setQueryParameter("formats", AAC_FORMAT).build()
        } else {
            url
        }
    val metadata =
        MediaMetadata
            .Builder()
            .setTitle(item.title)
            .setArtist(item.artist)
            .setAlbumTitle(item.collection)
            .setIsPlayable(true)
    val book = item.bookId
    if (book == null) {
        metadata
            .setAlbumArtist(albumArtist)
            .setExtras(musicExtras(item.albumId, track.gainDb, item.artistId))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    } else {
        metadata
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            .setExtras(
                Bundle().apply {
                    putString(BOOK_ID, book)
                    putLongArray(CHAPTER_STARTS, item.chapters.map { it.startMs }.toLongArray())
                    putStringArrayList(CHAPTER_TITLES, ArrayList(item.chapters.map { it.title }))
                },
            )
    }
    return MediaItem
        .Builder()
        .setMediaId(item.id)
        .setMediaMetadata(metadata.build())
        .setRequestMetadata(
            MediaItem.RequestMetadata
                .Builder()
                .setMediaUri(Uri.parse(url.toString()))
                .build(),
        ).build()
}

internal const val AAC_FORMAT = "mp4:aac"
internal const val ARTIST_ID = "com.ensignenterprises.audio.artistId"
internal const val ALBUM_ID = "com.ensignenterprises.audio.albumId"
internal const val CHAPTER_STARTS = "com.ensignenterprises.audio.chapterStarts"
internal const val CHAPTER_TITLES = "com.ensignenterprises.audio.chapterTitles"
