package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.library.ShelfEntry

/**
 * What recents show for the item playing: its story, the album if the queue
 * is that one album, or else the song.
 */
internal fun PlaybackTimeline.playedEntry(index: Int): ShelfEntry? =
    items.getOrNull(index)?.let { item ->
        val collection = item.collection ?: item.title
        val story = item.bookId?.let { ShelfEntry(it, collection, item.artist, book = true) }
        val album = item.albumId?.let { ShelfEntry(it, collection, item.artist, book = false) }
        val wholeAlbum = items.size > 1 && items.all { it.albumId == item.albumId }
        story
            ?: album?.takeIf { wholeAlbum }
            ?: ShelfEntry(item.id, item.title, item.artist, book = false, song = true, album = album)
    }
