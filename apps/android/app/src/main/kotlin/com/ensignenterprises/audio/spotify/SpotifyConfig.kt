package com.ensignenterprises.audio.spotify

import com.ensignenterprises.audio.BuildConfig

/**
 * The publisher's Spotify app: its public client ID and the redirect URI registered
 * with it. There's no client secret; sign-in uses PKCE. A build without these keeps
 * Spotify as "coming soon".
 */
internal data class SpotifyConfig(
    val clientId: String,
    val redirectUri: String,
) {
    companion object {
        fun of(
            clientId: String,
            redirectUri: String,
        ): SpotifyConfig? =
            if (clientId.isBlank() || redirectUri.isBlank()) {
                null
            } else {
                SpotifyConfig(clientId.trim(), redirectUri.trim())
            }

        fun fromBuild(): SpotifyConfig? = of(BuildConfig.SPOTIFY_CLIENT_ID, BuildConfig.SPOTIFY_REDIRECT_URI)
    }
}

/**
 * The fewest Web API scopes the library view needs: the user's playlists (private and
 * collaborative ones are hidden without the first two) and their saved songs and albums.
 * Playback asks the Spotify app separately for its own app-remote-control scope.
 */
internal val SPOTIFY_SCOPES = listOf("playlist-read-private", "playlist-read-collaborative", "user-library-read")
