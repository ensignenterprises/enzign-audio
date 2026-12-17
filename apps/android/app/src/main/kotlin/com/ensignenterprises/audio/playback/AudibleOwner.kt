package com.ensignenterprises.audio.playback

import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The components that can make sound in this app. */
internal enum class AudibleSource {
    /** Our own Media3 player, playing the paired server's library. */
    LIBRARY,

    /** The Spotify app, driven through App Remote. */
    SPOTIFY,

    /** Apple's MusicKit player, inside this app. */
    APPLE_MUSIC,
    READER,
}

/** The latest claim on the speaker. [serial] grows with every claim, so a repeated claim still reaches listeners. */
internal data class AudibleClaim(
    val source: AudibleSource,
    val serial: Long,
)

/**
 * Exactly one component owns audible playback at a time. A component claims the speaker
 * just before it starts making sound; every other component watches [claims] and pauses
 * when someone else takes over. Android's audio focus backs this up for apps we don't drive.
 */
internal class AudibleOwner {
    private val latest = MutableStateFlow<AudibleClaim?>(null)
    val claims: StateFlow<AudibleClaim?> = latest.asStateFlow()

    fun claim(source: AudibleSource) {
        latest.update { AudibleClaim(source, (it?.serial ?: 0) + 1) }
    }
}

/**
 * Makes our Media3 player claim the speaker whenever it's asked to play. [PlaybackService]
 * pauses it whenever another component claims the speaker.
 */
internal class LibraryClaim(
    private val owner: AudibleOwner,
) : Player.Listener {
    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        if (playWhenReady) owner.claim(AudibleSource.LIBRARY)
    }
}
