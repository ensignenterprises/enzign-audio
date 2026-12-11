package com.ensignenterprises.audio.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.ensignenterprises.audio.api.models.LibraryAlbumDetail
import com.ensignenterprises.audio.connection.PinnedServer

private fun albumQueue(
    detail: LibraryAlbumDetail,
    server: PinnedServer,
): List<MediaItem> =
    detail.tracks.map { track ->
        MediaItem
            .Builder()
            .setMediaId(track.id)
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist ?: detail.album.artist)
                    .setAlbumTitle(detail.album.title)
                    .setIsPlayable(true)
                    .build(),
            ).setRequestMetadata(
                MediaItem.RequestMetadata
                    .Builder()
                    .setMediaUri(Uri.parse(server.mediaUrl(track.mediaUrl).toString()))
                    .build(),
            ).build()
    }

internal fun Player.playAlbum(
    detail: LibraryAlbumDetail,
    index: Int,
    server: PinnedServer,
) {
    setMediaItems(albumQueue(detail, server), index, C.TIME_UNSET)
    prepare()
    play()
}
