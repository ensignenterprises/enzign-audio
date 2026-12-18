package com.ensignenterprises.audio.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player

internal const val GAIN = "com.ensignenterprises.audio.gainDb"

internal fun musicExtras(
    albumId: String?,
    gain: Double?,
    artistId: String? = null,
): Bundle? {
    if (albumId == null && gain == null && artistId == null) return null
    return Bundle().apply {
        if (albumId != null) putString(ALBUM_ID, albumId)
        if (artistId != null) putString(ARTIST_ID, artistId)
        if (gain != null && gain.isFinite()) putDouble(GAIN, gain)
    }
}

internal class TrackLevel(
    private val player: Player,
) : Player.Listener {
    private var base = player.volume
    private var applied = base

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        val metadata = mediaItem?.mediaMetadata
        val gain =
            if (metadata?.mediaType == MediaMetadata.MEDIA_TYPE_MUSIC) {
                metadata.extras?.getDouble(GAIN) ?: 0.0
            } else {
                0.0
            }
        if (player.volume != applied) base = player.volume
        applied = base * trackMultiplier(gain)
        player.volume = applied
    }
}
