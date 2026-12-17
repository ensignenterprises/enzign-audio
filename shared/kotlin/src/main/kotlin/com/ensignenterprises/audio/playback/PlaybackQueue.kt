package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaybackQueue
import com.ensignenterprises.audio.api.models.QueueSnapshot
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.progress.BookPosition
import okhttp3.HttpUrl

internal data class QueueEntry(
    val track: LibraryTrack,
    val item: PlaybackItem,
    val url: HttpUrl,
    val albumArtist: String? = null,
)

internal data class QueueStart(
    val entries: List<QueueEntry>,
    val index: Int,
    val positionMs: Long? = null,
    val shuffle: Boolean = false,
    val repeat: RepeatMode? = null,
    val speed: Float? = null,
)

internal fun PlaybackEngine.playAlbum(
    detail: LibraryAlbumDetail,
    index: Int,
    server: PairedOrigin,
    shuffle: Boolean = false,
) {
    val album = detail.album
    val entries =
        detail.tracks.map { track ->
            val entry = track.musicEntry(server)
            entry.copy(
                item =
                    entry.item.copy(
                        artist = track.artist ?: album.artist,
                        collection = album.title,
                        albumId = album.id,
                    ),
                albumArtist = album.artist,
            )
        }
    loadQueue(QueueStart(entries, index, shuffle = shuffle, speed = 1f))
}

internal fun PlaybackEngine.playTracks(
    tracks: List<LibraryTrack>,
    index: Int,
    server: PairedOrigin,
    shuffle: Boolean = false,
) {
    require(index in tracks.indices)
    loadQueue(QueueStart(tracks.map { it.musicEntry(server) }, index, shuffle = shuffle, speed = 1f))
}

private fun LibraryTrack.musicEntry(server: PairedOrigin): QueueEntry =
    QueueEntry(
        this,
        PlaybackItem(id, title, artist, collection, albumId, artistId = artistId),
        server.mediaUrl(mediaUrl),
    )

internal fun PlaybackEngine.enqueueMusic(
    track: LibraryTrack,
    next: Boolean,
) {
    val current = currentProgress()
    require(current.item?.music == true && PlaybackCommand.EDIT_QUEUE in current.commands)
    insertMusic(track.musicEntry(PairedOrigin), next)
}

internal fun PlaybackEngine.playBook(
    detail: LibraryBookDetail,
    index: Int,
    server: PairedOrigin,
    positionMs: Long = 0L,
) {
    require(index in detail.parts.indices)
    val book = detail.book
    val author = book.author ?: book.artist
    val entries = detail.parts.map { it.bookEntry(server, book.id, book.title, author ?: it.artist) }
    loadQueue(QueueStart(entries, index, positionMs.coerceAtLeast(0), repeat = RepeatMode.OFF))
}

internal fun PlaybackEngine.playSpokenTracks(
    tracks: List<LibraryTrack>,
    index: Int,
    shuffle: Boolean,
) {
    require(index in tracks.indices)
    val ordered =
        if (shuffle) {
            tracks
                .groupBy { it.bookId }
                .values
                .shuffled()
                .flatten()
        } else {
            tracks
        }
    val entries = ordered.map { it.bookEntry(PairedOrigin, requireNotNull(it.bookId), it.collection, it.artist) }
    loadQueue(QueueStart(entries, if (shuffle) 0 else index, positionMs = 0, repeat = RepeatMode.OFF))
}

internal fun PlaybackEngine.playStoryFolder(
    stories: List<LibraryBookDetail>,
    selected: Int,
    resume: BookPosition?,
) {
    val story = stories[selected]
    val entries =
        stories.flatMap { detail ->
            val book = detail.book
            detail.parts.map { part ->
                part.bookEntry(PairedOrigin, book.id, book.title, book.author ?: book.artist ?: part.artist)
            }
        }
    val part = story.parts.indexOfFirst { it.id == resume?.partId }
    val index = stories.take(selected).sumOf { it.parts.size } + part.coerceAtLeast(0)
    val position =
        if (part >= 0 && resume != null) {
            val duration = story.parts[part].durationMs
            resume.positionMs.coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
        } else {
            0
        }
    val rate = resume?.rate?.coerceIn(MIN_RATE, MAX_RATE)
    loadQueue(QueueStart(entries, index, position, repeat = RepeatMode.OFF, speed = rate))
}

private fun LibraryTrack.bookEntry(
    server: PairedOrigin,
    book: String,
    collection: String?,
    artist: String?,
): QueueEntry {
    val cues = chapters.sortedBy { it.startMs }.distinctBy { it.startMs }.map { PlaybackChapter(it.startMs, it.title) }
    val item = PlaybackItem(id, title, artist, collection, bookId = book, chapters = cues)
    return QueueEntry(this, item, server.mediaUrl(mediaUrl))
}

internal const val MAX_SAVED_TRACKS = 500
internal const val MIN_RATE = 0.25f
internal const val MAX_RATE = 4f

internal fun PlaybackEngine.snapshotQueue(): QueueSnapshot {
    val state = currentProgress()
    require(state.timeline.items.size in 1..MAX_SAVED_TRACKS)
    val order =
        if (state.shuffle) {
            state.timeline.shuffledIndices
        } else {
            state.timeline.items.indices
                .toList()
        }
    val mode =
        when (state.repeat) {
            RepeatMode.ONE -> QueueSnapshot.RepeatMode.one
            RepeatMode.ALL -> QueueSnapshot.RepeatMode.all
            RepeatMode.OFF -> QueueSnapshot.RepeatMode.off
        }
    return QueueSnapshot(
        trackIds = order.map { state.timeline.items[it].id },
        index = order.indexOf(state.itemIndex),
        positionMs = state.positionMs,
        playbackRate = state.speed,
        repeatMode = mode,
        bookId = state.item?.bookId?.takeIf { book -> state.timeline.items.all { it.bookId == book } },
        mode = if (state.isBook) QueueSnapshot.Mode.spoken else QueueSnapshot.Mode.standard,
    )
}

internal fun PlaybackEngine.resumeQueue(queue: PlaybackQueue) {
    val q = queue.snapshot
    require(q.index in queue.tracks.indices && q.trackIds == queue.tracks.map { it.id })
    require(q.playbackRate in MIN_RATE..MAX_RATE && q.positionMs >= 0)
    val book = q.bookId
    val spoken = q.mode?.let { it == QueueSnapshot.Mode.spoken } ?: (book != null)
    val entries =
        queue.tracks.map { track ->
            require(book == null || track.bookId == book)
            if (spoken) {
                track.bookEntry(PairedOrigin, requireNotNull(track.bookId), track.collection, track.artist)
            } else {
                track.musicEntry(PairedOrigin)
            }
        }
    val repeat =
        when (q.repeatMode) {
            QueueSnapshot.RepeatMode.one -> RepeatMode.ONE
            QueueSnapshot.RepeatMode.all -> RepeatMode.ALL
            QueueSnapshot.RepeatMode.off -> RepeatMode.OFF
        }
    loadQueue(QueueStart(entries, q.index, q.positionMs, repeat = repeat, speed = q.playbackRate))
}
