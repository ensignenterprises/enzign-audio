package com.ensignenterprises.audio.spotify

import com.ensignenterprises.audio.spotify.web.TokenResponse
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/** A sign-in the browser is working on: what to check the redirect against, and the PKCE secret. */
internal class PendingSignIn(
    val state: String,
    val pkce: Pkce,
) {
    companion object {
        private const val STATE_BYTES = 32

        fun create(random: SecureRandom = SecureRandom()): PendingSignIn {
            val state = randomUrlToken(random, STATE_BYTES)
            return PendingSignIn(state, Pkce.create(random))
        }
    }
}

/** What the redirect back from Spotify said. */
internal sealed interface SpotifyRedirect {
    data class Code(
        val code: String,
    ) : SpotifyRedirect

    /** Spotify reported [error], such as `access_denied`. */
    data class Refused(
        val error: String,
    ) : SpotifyRedirect

    /** Not an answer to our sign-in: a different URI, an unknown state, or no code. Ignore it. */
    data object Foreign : SpotifyRedirect
}

/** Spotify turned a code or refresh token down, so the user must sign in again. */
internal class SpotifyAuthRejected(
    message: String,
) : IOException(message)

/**
 * OAuth 2.0 Authorization Code with PKCE against Spotify's accounts service, for a public
 * client: no client secret ever ships in the app.
 */
internal class SpotifyAuthorization(
    private val config: SpotifyConfig,
    private val http: OkHttpClient,
    private val accounts: HttpUrl = ACCOUNTS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val tokenJson = spotifyMoshi.adapter(TokenResponse::class.java)

    fun authorizeUrl(pending: PendingSignIn): HttpUrl =
        accounts
            .newBuilder()
            .addPathSegment("authorize")
            .addQueryParameter("client_id", config.clientId)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("redirect_uri", config.redirectUri)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", pending.pkce.challenge)
            .addQueryParameter("state", pending.state)
            .addQueryParameter("scope", SPOTIFY_SCOPES.joinToString(" "))
            .build()

    fun parseRedirect(
        redirect: String,
        pending: PendingSignIn?,
    ): SpotifyRedirect {
        val uri =
            try {
                URI(redirect)
            } catch (_: URISyntaxException) {
                null
            }
        val expected = URI(config.redirectUri)
        if (uri == null || !uri.matchesRedirect(expected) || pending == null) return SpotifyRedirect.Foreign
        val query = queryParameters(uri.rawQuery) ?: return SpotifyRedirect.Foreign
        val state = query["state"]
        val code = query["code"]
        val error = query["error"]
        return when {
            state == null || !constantTimeEquals(state, pending.state) -> SpotifyRedirect.Foreign
            !error.isNullOrBlank() && code == null -> SpotifyRedirect.Refused(error)
            !code.isNullOrBlank() && error == null -> SpotifyRedirect.Code(code)
            else -> SpotifyRedirect.Foreign
        }
    }

    suspend fun exchange(
        code: String,
        pending: PendingSignIn,
    ): SpotifyTokens =
        requestTokens(
            FormBody
                .Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", config.redirectUri)
                .add("client_id", config.clientId)
                .add("code_verifier", pending.pkce.verifier)
                .build(),
            previousRefresh = null,
        )

    suspend fun refresh(tokens: SpotifyTokens): SpotifyTokens =
        requestTokens(
            FormBody
                .Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", tokens.refreshToken)
                .add("client_id", config.clientId)
                .build(),
            previousRefresh = tokens.refreshToken,
        )

    private suspend fun requestTokens(
        form: FormBody,
        previousRefresh: String?,
    ): SpotifyTokens =
        withContext(Dispatchers.IO) {
            val request =
                Request
                    .Builder()
                    .url(accounts.resolve("api/token")!!)
                    .post(form)
                    .build()
            val requestedAt = clock()
            http.newCall(request).execute().use { response ->
                // 400 and 401 mean the code or refresh token is no good; anything else may pass.
                if (response.code == HTTP_BAD_REQUEST || response.code == HTTP_UNAUTHORIZED) {
                    throw SpotifyAuthRejected("Spotify rejected the token request (${response.code})")
                }
                if (!response.isSuccessful) throw IOException("Spotify token request failed (${response.code})")
                val body =
                    try {
                        response.body?.source()?.let(tokenJson::fromJson)
                    } catch (e: JsonDataException) {
                        throw IOException("Unreadable Spotify token response", e)
                    } catch (e: JsonEncodingException) {
                        throw IOException("Unreadable Spotify token response", e)
                    }
                body?.toTokens(previousRefresh, requestedAt) ?: throw IOException("Incomplete Spotify token response")
            }
        }

    /** The tokens in a Bearer token response, or null when something they need is missing. */
    private fun TokenResponse.toTokens(
        previousRefresh: String?,
        requestedAt: Long,
    ): SpotifyTokens? {
        val access = accessToken?.takeIf { it.isNotEmpty() }
        val refresh = refreshToken?.takeIf { it.isNotEmpty() } ?: previousRefresh
        val lifetime = expiresIn?.takeIf { it > 0 }
        val bearer = tokenType.equals("Bearer", ignoreCase = true)
        if (access == null || refresh == null || lifetime == null) return null
        val expiresAt = requestedAt + lifetime * MILLIS_PER_SECOND
        return if (bearer) SpotifyTokens(access, refresh, expiresAt, scope.orEmpty()) else null
    }

    companion object {
        val ACCOUNTS = "https://accounts.spotify.com/".toHttpUrl()
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val MILLIS_PER_SECOND = 1000L
    }
}

private fun URI.matchesRedirect(expected: URI): Boolean =
    scheme.equals(expected.scheme, ignoreCase = true) &&
        rawAuthority.equals(expected.rawAuthority, ignoreCase = true) &&
        rawPath == expected.rawPath &&
        rawFragment == null

private fun queryParameters(rawQuery: String?): Map<String, String>? {
    val parameters = mutableMapOf<String, String>()
    for (pair in rawQuery.orEmpty().split('&')) {
        val name = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
        val value = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
        if (parameters.put(name, value) != null) return null
    }
    return parameters
}

private fun constantTimeEquals(
    a: String,
    b: String,
): Boolean = MessageDigest.isEqual(a.encodeToByteArray(), b.encodeToByteArray())
