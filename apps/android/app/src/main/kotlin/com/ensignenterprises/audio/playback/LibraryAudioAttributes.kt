package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** Media3 pauses speech on duckable interruptions and ducks music where Android permits it. */
@OptIn(UnstableApi::class)
internal class LibraryAudioAttributes(
    private val player: ExoPlayer,
) : Player.Listener {
    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        val spoken = mediaItem?.mediaMetadata?.extras?.containsKey(BOOK_ID) == true
        val type = if (spoken) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MUSIC
        player.setAudioAttributes(
            AudioAttributes
                .Builder()
                .setContentType(type)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true,
        )
    }
}
