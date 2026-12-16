package com.ensignenterprises.audio.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlin.math.pow

private const val GAIN = "com.ensignenterprises.audio.gainDb"
private const val MIN_GAIN = -24.0
private const val DECIBEL_DIVISOR = 20.0

internal fun musicExtras(
    albumId: String?,
    gain: Double?,
): Bundle? {
    if (albumId == null && gain == null) return null
    return Bundle().apply {
        if (albumId != null) putString(ALBUM_ID, albumId)
        if (gain != null && gain.isFinite()) putDouble(GAIN, gain)
    }
}

internal fun trackMultiplier(gain: Double): Float =
    if (gain.isFinite()) {
        10.0.pow(gain.coerceIn(MIN_GAIN, 0.0) / DECIBEL_DIVISOR).toFloat()
    } else {
        1f
    }

/** Attenuate the app's audio only. Retain controller volume changes, including mute. */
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
