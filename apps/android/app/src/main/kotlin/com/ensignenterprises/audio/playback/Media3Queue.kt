package com.ensignenterprises.audio.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.ensignenterprises.audio.api.models.LibraryChapter
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The audio as Media3 can play it: the server converts formats that Android can't decode. */
private fun media3Url(
    codec: String,
    url: HttpUrl,
): HttpUrl =
    if (codec == "alac" || codec.startsWith("wma")) {
        url.newBuilder().setQueryParameter("formats", AAC_FORMAT).build()
    } else {
        url
    }

/** The same as a path, which is what a download saves. */
internal fun media3Path(track: LibraryTrack): String {
    val url = media3Url(track.codec, PairedOrigin.mediaUrl(track.mediaUrl))
    return url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
}

internal fun QueueEntry.media3Item(): MediaItem {
    val url = media3Url(track.codec, url)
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
            .setExtras(musicExtras(item.albumId, track.gainDb, item.artistId).withTrack(track))
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
    } else {
        metadata
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
            .setExtras(
                Bundle()
                    .apply {
                        putString(BOOK_ID, book)
                        storyResume?.let { resume ->
                            putInt(STORY_PART_OFFSET, resume.partOffset)
                            putLong(STORY_POSITION, resume.positionMs)
                        }
                        putLongArray(CHAPTER_STARTS, item.chapters.map { it.startMs }.toLongArray())
                        val ends = track.chapters.associate { it.startMs to it.endMs }
                        putLongArray(CHAPTER_ENDS, item.chapters.map { ends[it.startMs] ?: it.startMs }.toLongArray())
                        putStringArrayList(CHAPTER_TITLES, ArrayList(item.chapters.map { it.title }))
                    }.withTrack(track),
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

internal val MediaItem.bookId: String? get() = mediaMetadata.extras?.getString(BOOK_ID)

/** Also updates the request, which the saved queue and the controllers see. */
internal fun MediaItem.withMediaUrl(url: HttpUrl): MediaItem {
    val uri = Uri.parse(url.toString())
    return buildUpon()
        .setUri(uri)
        .setRequestMetadata(requestMetadata.buildUpon().setMediaUri(uri).build())
        .build()
}

internal const val AAC_FORMAT = "mp4:aac"
internal const val ARTIST_ID = "com.ensignenterprises.audio.artistId"
internal const val ALBUM_ID = "com.ensignenterprises.audio.albumId"
internal const val CHAPTER_STARTS = "com.ensignenterprises.audio.chapterStarts"
private const val CHAPTER_ENDS = "com.ensignenterprises.audio.chapterEnds"
internal const val CHAPTER_TITLES = "com.ensignenterprises.audio.chapterTitles"

private const val STORY_PART_OFFSET = "com.ensignenterprises.audio.storyPartOffset"
private const val STORY_POSITION = "com.ensignenterprises.audio.storyPosition"

internal fun MediaItem.storyResume(fromBook: String?): StoryResume? {
    val extras = mediaMetadata.extras
    if (extras == null || fromBook == extras.getString(BOOK_ID) || !extras.containsKey(STORY_POSITION)) return null
    return StoryResume(extras.getInt(STORY_PART_OFFSET), extras.getLong(STORY_POSITION))
}

private const val TRACK_DURATION = "com.ensignenterprises.audio.trackDuration"
private const val TRACK_CODEC = "com.ensignenterprises.audio.trackCodec"
private const val TRACK_COVER = "com.ensignenterprises.audio.trackCover"

private fun Bundle?.withTrack(track: LibraryTrack): Bundle =
    (this ?: Bundle()).apply {
        putLong(TRACK_DURATION, track.durationMs)
        putString(TRACK_CODEC, track.codec)
        putBoolean(TRACK_COVER, track.hasCover)
    }

internal val MediaItem.catalogDurationMs: Long get() = mediaMetadata.extras?.getLong(TRACK_DURATION) ?: 0L

internal fun MediaItem.localTrack(): LocalPlaybackTrack? {
    val url =
        requestMetadata.mediaUri
            ?.toString()
            ?.toHttpUrlOrNull()
            ?.takeIf { PairedOrigin.sameOrigin(it) && it.fragment == null }
            ?: return null
    val path = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
    val item = playbackItem()
    val extras = mediaMetadata.extras
    val ends = extras?.getLongArray(CHAPTER_ENDS)
    return LocalPlaybackTrack(
        LibraryTrack(
            id = mediaId,
            mediaUrl = path,
            title = item.title,
            durationMs = catalogDurationMs,
            codec = extras?.getString(TRACK_CODEC).orEmpty(),
            hasCover = extras?.getBoolean(TRACK_COVER) == true,
            chapters =
                item.chapters.mapIndexed { index, chapter ->
                    LibraryChapter(chapter.title, chapter.startMs, ends?.getOrNull(index) ?: chapter.startMs)
                },
            artist = item.artist,
            artistId = item.artistId,
            albumId = item.albumId,
            bookId = item.bookId,
            collection = item.collection,
            gainDb = extras?.getDouble(GAIN)?.takeIf { extras.containsKey(GAIN) },
        ),
        mediaMetadata.albumArtist?.toString(),
        storyResume(fromBook = null),
    )
}
