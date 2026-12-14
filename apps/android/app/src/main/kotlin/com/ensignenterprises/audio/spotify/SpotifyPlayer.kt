package com.ensignenterprises.audio.spotify

import android.graphics.Bitmap
import androidx.annotation.StringRes
import com.ensignenterprises.audio.R
import kotlinx.coroutines.flow.StateFlow

/** What the Spotify app is playing, as App Remote reports it. */
internal data class SpotifyNowPlaying(
    val title: String,
    val artist: String,
    val paused: Boolean,
    val artwork: Bitmap? = null,
)

/** Why a tapped item opened in Spotify instead of playing here. */
internal enum class SpotifyFallback {
    /** The Spotify app isn't installed. */
    NOT_INSTALLED,

    /** The account can't choose what to play: playing on demand needs Spotify Premium. */
    NEEDS_PREMIUM,

    /** The Spotify app didn't connect: the user declined, isn't logged in there, or it failed. */
    NOT_CONNECTED,
}

/** Playback of Spotify content. Spotify plays it in its own app; we only ask. */
internal interface SpotifyPlayer {
    val nowPlaying: StateFlow<SpotifyNowPlaying?>

    /** Plays [uri], or calls [fallback] when it can't, so the caller can open the item in Spotify. */
    fun play(
        uri: String,
        fallback: (SpotifyFallback) -> Unit,
    )

    fun togglePause()

    /** Lets go of the Spotify app. What it's playing keeps playing. */
    fun close()
}

@get:StringRes
internal val SpotifyFallback.message: Int
    get() =
        when (this) {
            SpotifyFallback.NOT_INSTALLED -> R.string.spotify_needs_app
            SpotifyFallback.NEEDS_PREMIUM -> R.string.spotify_needs_premium
            SpotifyFallback.NOT_CONNECTED -> R.string.spotify_not_connected
        }
