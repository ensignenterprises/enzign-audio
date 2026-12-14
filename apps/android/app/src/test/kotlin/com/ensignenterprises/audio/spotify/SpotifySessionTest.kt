package com.ensignenterprises.audio.spotify

import com.ensignenterprises.audio.streaming.SealedFile
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.SoftwareKey
import com.ensignenterprises.audio.streaming.StreamingAccount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpotifySessionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer().apply { start() }
    private val config = SpotifyConfig("0123456789abcdef0123456789abcdef", "com.example.test://spotify/callback")
    private val key = SoftwareKey()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var now = 0L

    private val store by lazy { SpotifyTokenStore(SealedFile(folder.root.resolve("spotify"), key)) }

    private fun session(configured: Boolean = true) =
        SpotifySession(
            authorization = authorization().takeIf { configured },
            store = store,
            scope = scope,
            io = Dispatchers.Unconfined,
            clock = { now },
            openBrowser = { _, _ -> },
        )

    private fun authorization() = SpotifyAuthorization(config, OkHttpClient(), server.url("/"), clock = { now })

    @After
    fun stop() = server.shutdown()

    @Test
    fun aBuildWithoutKeysCannotSignIn() {
        assertNull(SpotifyConfig.of("", ""))
        assertNull(SpotifyConfig.of("0123456789abcdef0123456789abcdef", " "))
        val session = session(configured = false)
        assertEquals(StreamingAccount.Unavailable, session.account.value)
        assertNull(session.beginSignIn())
        assertEquals(StreamingAccount.Unavailable, session.account.value)
    }

    @Test
    fun signingInSealsTheTokensAndSignOutDeletesThem() =
        runBlocking {
            val session = session()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            server.enqueue(tokens("a1", "r1", 3600))
            signIn(session)
            assertEquals(StreamingAccount.SignedIn, session.account.value)
            assertEquals("r1", store.read()?.refreshToken)
            assertEquals("a1", session.accessToken())

            session.signOut()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            assertNull(store.read())
            assertNull(key.key)
            assertNull(session.accessToken())
        }

    @Test
    fun aSavedSignInComesBackOnTheNextLaunch() =
        runBlocking {
            store.write(SpotifyTokens("a1", "r1", 10_000_000, "s"))
            val session = session()
            assertEquals(StreamingAccount.SignedIn, session.account.first { it == StreamingAccount.SignedIn })
            assertEquals("a1", session.accessToken())
        }

    @Test
    fun anUnreadableSavedSignInIsDeleted() =
        runBlocking {
            store.write(SpotifyTokens("a1", "r1", 10_000_000, "s"))
            key.key = null
            val session = session()
            assertEquals(StreamingAccount.Failed(SignInProblem.STORAGE), session.account.value)
            assertFalse(folder.root.resolve("spotify").exists())
        }

    @Test
    fun anExpiredTokenIsRefreshedAndSaved() =
        runBlocking {
            val session = session()
            server.enqueue(tokens("a1", "r1", 3600))
            signIn(session)
            server.takeRequest()
            now = 3_600_000
            server.enqueue(tokens("a2", null, 3600))
            assertEquals("a2", session.accessToken())
            assertEquals("refresh_token", formOf(server.takeRequest().body.readUtf8())["grant_type"])
            assertEquals(SpotifyTokens("a2", "r1", 7_200_000, "s"), store.read())
            // Still fresh: no second request.
            assertEquals("a2", session.accessToken())
            assertEquals(2, server.requestCount)
        }

    @Test
    fun aTokenSpotifyTurnedDownIsRefreshedEvenBeforeItExpires() =
        runBlocking {
            val session = session()
            server.enqueue(tokens("a1", "r1", 3600))
            signIn(session)
            server.enqueue(tokens("a2", "r2", 3600))
            assertEquals("a2", session.accessToken(rejected = "a1"))
            // A stale rejection from before the refresh doesn't refresh again.
            assertEquals("a2", session.accessToken(rejected = "a1"))
            assertEquals(2, server.requestCount)
        }

    @Test
    fun aRefusedRefreshSignsTheUserOut() =
        runBlocking {
            val session = session()
            server.enqueue(tokens("a1", "r1", 3600))
            signIn(session)
            now = 3_600_000
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
            assertNull(session.accessToken())
            assertEquals(StreamingAccount.Failed(SignInProblem.EXPIRED), session.account.value)
            assertNull(store.read())
        }

    @Test
    fun declinedAndAbandonedSignInsLeaveTheUserSignedOut() =
        runBlocking {
            val session = session()
            val state = stateOf(session.beginSignIn()!!)
            session.complete("${config.redirectUri}?error=access_denied&state=$state")
            assertEquals(StreamingAccount.Failed(SignInProblem.DENIED), session.account.value)

            session.beginSignIn()
            assertEquals(StreamingAccount.SigningIn, session.account.value)
            session.browserReturned()
            assertEquals(StreamingAccount.SignedOut, session.account.value)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun aForgedRedirectIsIgnored() =
        runBlocking {
            val session = session()
            session.beginSignIn()
            session.complete("${config.redirectUri}?code=stolen&state=forged")
            assertEquals(StreamingAccount.SigningIn, session.account.value)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun aRedirectIsRedeemedOnlyOnce() =
        runBlocking {
            val session = session()
            server.enqueue(tokens("a1", "r1", 3600))
            val redirect = redirectFor(session)
            session.complete(redirect)
            withTimeout(TIMEOUT) { session.account.first { it == StreamingAccount.SignedIn } }
            session.complete(redirect)
            assertEquals(1, server.requestCount)
        }

    @Test
    fun aSignInThatCannotReachSpotifySaysSo() =
        runBlocking {
            val session = session()
            server.enqueue(MockResponse().setResponseCode(500))
            session.complete(redirectFor(session))
            assertEquals(
                StreamingAccount.Failed(SignInProblem.NETWORK),
                withTimeout(TIMEOUT) { session.account.first { it is StreamingAccount.Failed } },
            )
            assertNull(store.read())
        }

    private suspend fun signIn(session: SpotifySession) {
        session.complete(redirectFor(session))
        withTimeout(TIMEOUT) { session.account.first { it != StreamingAccount.SigningIn } }
    }

    private fun redirectFor(session: SpotifySession): String {
        val state = stateOf(session.beginSignIn()!!)
        return "${config.redirectUri}?code=the-code&state=$state"
    }

    private fun stateOf(authorizeUrl: String) = authorizeUrl.toHttpUrl().queryParameter("state")!!

    private fun tokens(
        access: String,
        refresh: String?,
        lifetime: Long,
    ): MockResponse {
        val refreshField = refresh?.let { ""","refresh_token":"$it"""" }.orEmpty()
        return MockResponse().setBody(
            """{"access_token":"$access","token_type":"Bearer","expires_in":$lifetime,"scope":"s"$refreshField}""",
        )
    }

    private fun formOf(body: String) = body.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
