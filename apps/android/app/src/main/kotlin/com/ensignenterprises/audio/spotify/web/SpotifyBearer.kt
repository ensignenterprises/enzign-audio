package com.ensignenterprises.audio.spotify.web

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** No Spotify account is signed in, or Spotify ended the sign-in. */
internal class SpotifySignedOut : IOException("Not signed in to Spotify")

/**
 * Adds the access token to Web API calls. On a 401 it hands the refused token back to
 * [token] for a refreshed one and retries once; [token] returns null once signed out.
 */
internal class SpotifyBearer(
    private val token: suspend (rejected: String?) -> String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val first = runBlocking { token(null) } ?: throw SpotifySignedOut()
        val response = chain.proceed(chain.request().authorized(first))
        if (response.code != HTTP_UNAUTHORIZED) return response
        response.close()
        val renewed = runBlocking { token(first) } ?: throw SpotifySignedOut()
        return chain.proceed(chain.request().authorized(renewed))
    }

    private fun Request.authorized(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    private companion object {
        const val HTTP_UNAUTHORIZED = 401
    }
}
