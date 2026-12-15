package com.ensignenterprises.audio.spotify

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

/** A signed-in Spotify account's tokens. They stay sealed on this phone. */
internal data class SpotifyTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMillis: Long,
    val scope: String,
) {
    /** Whether the access token is still good for at least [marginMillis]. */
    fun freshAt(
        nowMillis: Long,
        marginMillis: Long = EXPIRY_MARGIN_MILLIS,
    ): Boolean = nowMillis + marginMillis < expiresAtMillis

    override fun toString() = "SpotifyTokens(expiresAtMillis=$expiresAtMillis, scope=$scope)"

    companion object {
        const val EXPIRY_MARGIN_MILLIS = 60_000L
    }
}

internal val spotifyMoshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
