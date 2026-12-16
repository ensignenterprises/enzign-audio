package com.ensignenterprises.audio.spotify

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder

class SpotifyAuthorizationTest {
    private val server = MockWebServer().apply { start() }
    private val config = SpotifyConfig("0123456789abcdef0123456789abcdef", "com.example.test://spotify/callback")
    private val auth = SpotifyAuthorization(config, OkHttpClient(), server.url("/"), clock = { NOW })
    private val pending = PendingSignIn.create()

    @After
    fun stop() = server.shutdown()

    @Test
    fun theSignInPageAsksForACodeWithPkceAndOnlyTheLibraryScopes() {
        val url = auth.authorizeUrl(pending)
        assertEquals("/authorize", url.encodedPath)
        assertEquals(config.clientId, url.queryParameter("client_id"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals(config.redirectUri, url.queryParameter("redirect_uri"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(pending.pkce.challenge, url.queryParameter("code_challenge"))
        assertEquals(pending.state, url.queryParameter("state"))
        assertEquals("playlist-read-private playlist-read-collaborative user-library-read", url.queryParameter("scope"))
        assertNull(url.queryParameter("client_secret"))
        assertFalse(url.toString().contains(pending.pkce.verifier))
    }

    @Test
    fun ambiguousCallbacksDoNotConsumeTheSignIn() {
        val target = config.redirectUri
        val state = pending.state
        val callbacks =
            listOf(
                "$target?code=abc&state=other&state=$state",
                "$target?code=abc&%63ode=def&state=$state",
                "$target?code=abc&error=access_denied&state=$state",
                "$target?code=abc&state=$state#fragment",
                "com.example.test://extra@spotify/callback?code=abc&state=$state",
                "com.example.test://spotify/%63allback?code=abc&state=$state",
            )
        callbacks.forEach { assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect(it, pending)) }
    }

    @Test
    fun onlyARedirectAnsweringOurSignInIsAccepted() {
        val base = config.redirectUri
        assertEquals(SpotifyRedirect.Code("abc"), auth.parseRedirect("$base?code=abc&state=${pending.state}", pending))
        assertEquals(
            SpotifyRedirect.Refused("access_denied"),
            auth.parseRedirect("$base?error=access_denied&state=${pending.state}", pending),
        )
        assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect("$base?code=abc&state=forged", pending))
        assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect("$base?code=abc", pending))
        assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect("$base?code=abc&state=${pending.state}", null))
        assertEquals(
            SpotifyRedirect.Foreign,
            auth.parseRedirect("com.example.test://spotify/other?code=abc&state=${pending.state}", pending),
        )
        assertEquals(
            SpotifyRedirect.Foreign,
            auth.parseRedirect("com.evil://spotify/callback?code=abc&state=${pending.state}", pending),
        )
        assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect("$base?state=${pending.state}", pending))
        assertEquals(SpotifyRedirect.Foreign, auth.parseRedirect("not a uri ::", pending))
    }

    @Test
    fun theCodeIsRedeemedWithTheVerifierAndNoSecret() =
        runBlocking {
            server.enqueue(
                tokens(
                    """{"access_token":"a1","token_type":"Bearer","expires_in":3600,"refresh_token":"r1",
                    "scope":"user-library-read"}""",
                ),
            )
            val issued = auth.exchange("the-code", pending)
            assertEquals(SpotifyTokens("a1", "r1", NOW + 3_600_000, "user-library-read"), issued)
            val request = server.takeRequest()
            assertEquals("/api/token", request.path)
            assertEquals("POST", request.method)
            val form = form(request.body.readUtf8())
            assertEquals("authorization_code", form["grant_type"])
            assertEquals("the-code", form["code"])
            assertEquals(config.redirectUri, form["redirect_uri"])
            assertEquals(config.clientId, form["client_id"])
            assertEquals(pending.pkce.verifier, form["code_verifier"])
            assertFalse(form.containsKey("client_secret"))
            assertNull(request.getHeader("Authorization"))
        }

    @Test
    fun aRefreshKeepsTheOldRefreshTokenWhenSpotifySendsNoNewOne() =
        runBlocking {
            server.enqueue(tokens("""{"access_token":"a2","token_type":"bearer","expires_in":60}"""))
            val renewed = auth.refresh(SpotifyTokens("a1", "r1", 0, "s"))
            assertEquals("a2", renewed.accessToken)
            assertEquals("r1", renewed.refreshToken)
            val form = form(server.takeRequest().body.readUtf8())
            assertEquals("refresh_token", form["grant_type"])
            assertEquals("r1", form["refresh_token"])
            assertEquals(config.clientId, form["client_id"])
        }

    @Test
    fun aRotatedRefreshTokenReplacesTheOldOne() =
        runBlocking {
            server.enqueue(
                tokens("""{"access_token":"a2","token_type":"Bearer","expires_in":60,"refresh_token":"r2"}"""),
            )
            assertEquals("r2", auth.refresh(SpotifyTokens("a1", "r1", 0, "s")).refreshToken)
        }

    @Test
    fun aRefusedGrantIsRejectionButAnOutageIsNot() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
            try {
                auth.refresh(SpotifyTokens("a1", "r1", 0, "s"))
                fail("expected a rejection")
            } catch (_: SpotifyAuthRejected) {
            }
            server.enqueue(MockResponse().setResponseCode(503))
            try {
                auth.refresh(SpotifyTokens("a1", "r1", 0, "s"))
                fail("expected a failure")
            } catch (e: IOException) {
                assertFalse(e is SpotifyAuthRejected)
            }
        }

    @Test
    fun anIncompleteTokenResponseIsRefused() =
        runBlocking {
            listOf(
                """{"token_type":"Bearer","expires_in":60,"refresh_token":"r"}""",
                """{"access_token":"a","token_type":"Bearer","refresh_token":"r"}""",
                """{"access_token":"a","token_type":"MAC","expires_in":60,"refresh_token":"r"}""",
                """{"access_token":"a","token_type":"Bearer","expires_in":60}""",
                """not json""",
            ).forEach { body ->
                server.enqueue(tokens(body))
                try {
                    auth.exchange("c", pending)
                    fail("accepted $body")
                } catch (e: IOException) {
                    assertTrue(e !is SpotifyAuthRejected)
                }
            }
        }

    @Test
    fun tokensNeverAppearInLogsOrMessages() {
        val tokens = SpotifyTokens("secret-access", "secret-refresh", 1, "s")
        assertFalse(tokens.toString().contains("secret"))
    }

    private fun tokens(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun form(body: String) =
        body.split('&').associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

    private companion object {
        const val NOW = 1_000_000L
    }
}
