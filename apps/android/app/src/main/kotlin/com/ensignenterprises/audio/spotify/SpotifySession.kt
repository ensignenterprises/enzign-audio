package com.ensignenterprises.audio.spotify

import android.content.ActivityNotFoundException
import android.content.Context
import com.ensignenterprises.audio.streaming.SignInProblem
import com.ensignenterprises.audio.streaming.StreamingAccount
import com.ensignenterprises.audio.streaming.StreamingService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * The phone's Spotify sign-in. Sign-in runs in a browser tab; the redirect comes back to
 * [complete]. Tokens are sealed on this phone, refreshed when they expire, and deleted
 * on sign-out. With no [authorization] (a build without the publisher's client ID) the
 * account stays [StreamingAccount.Unavailable].
 *
 * [signIn], [complete] and [browserReturned] run on the main thread.
 */
@Suppress("TooManyFunctions")
internal class SpotifySession(
    private val authorization: SpotifyAuthorization?,
    private val store: SpotifyTokenStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val openBrowser: (Context, String) -> Unit = ::openSignInTab,
) : StreamingService {
    private val mutableAccount =
        MutableStateFlow(if (authorization == null) StreamingAccount.Unavailable else StreamingAccount.SignedOut)
    override val account = mutableAccount.asStateFlow()

    private val lock = Mutex()
    private var tokens: SpotifyTokens? = null
    private var pending: PendingSignIn? = null
    private var redeeming = false

    init {
        if (authorization != null) scope.launch { restore() }
    }

    private suspend fun restore() {
        lock.withLock {
            val saved =
                try {
                    withContext(io) { store.read() }
                } catch (_: IOException) {
                    clearQuietly()
                    val unreadable = StreamingAccount.Failed(SignInProblem.STORAGE)
                    mutableAccount.compareAndSet(StreamingAccount.SignedOut, unreadable)
                    return
                }
            if (saved != null) {
                tokens = saved
                mutableAccount.compareAndSet(StreamingAccount.SignedOut, StreamingAccount.SignedIn)
            }
        }
    }

    override fun signIn(context: Context) {
        val url = beginSignIn() ?: return
        try {
            openBrowser(context, url)
        } catch (_: ActivityNotFoundException) {
            pending = null
            mutableAccount.value = StreamingAccount.Failed(SignInProblem.NO_BROWSER)
        }
    }

    /** Starts a sign-in and returns the page to open, or null when this build can't sign in. */
    internal fun beginSignIn(): String? {
        val auth = authorization ?: return null
        val request = PendingSignIn.create()
        pending = request
        redeeming = false
        mutableAccount.value = StreamingAccount.SigningIn
        return auth.authorizeUrl(request).toString()
    }

    /** Handles the redirect back from Spotify. Anything that isn't the answer to our open sign-in is ignored. */
    fun complete(redirect: String) {
        val auth = authorization ?: return
        val request = pending ?: return
        when (val answer = auth.parseRedirect(redirect, request)) {
            SpotifyRedirect.Foreign -> Unit
            is SpotifyRedirect.Refused -> {
                pending = null
                val problem = if (answer.error == "access_denied") SignInProblem.DENIED else SignInProblem.REJECTED
                mutableAccount.value = StreamingAccount.Failed(problem)
            }
            is SpotifyRedirect.Code -> {
                pending = null
                redeeming = true
                scope.launch {
                    val outcome = redeem(auth, answer.code, request)
                    redeeming = false
                    mutableAccount.value = outcome
                }
            }
        }
    }

    /** The app came back to the front. If the browser closed without an answer, the sign-in was cancelled. */
    fun browserReturned() {
        if (pending != null && !redeeming && account.value == StreamingAccount.SigningIn) {
            pending = null
            mutableAccount.value = StreamingAccount.SignedOut
        }
    }

    @Suppress("ReturnCount")
    private suspend fun redeem(
        auth: SpotifyAuthorization,
        code: String,
        request: PendingSignIn,
    ): StreamingAccount {
        val fresh =
            try {
                auth.exchange(code, request)
            } catch (_: SpotifyAuthRejected) {
                return StreamingAccount.Failed(SignInProblem.REJECTED)
            } catch (_: IOException) {
                return StreamingAccount.Failed(SignInProblem.NETWORK)
            }
        return lock.withLock {
            try {
                withContext(io) { store.write(fresh) }
                tokens = fresh
                StreamingAccount.SignedIn
            } catch (_: IOException) {
                clearQuietly()
                StreamingAccount.Failed(SignInProblem.STORAGE)
            }
        }
    }

    /**
     * A current access token, or null when signed out. Pass the token Spotify just turned
     * down as [rejected] to force a refresh. A refresh Spotify refuses signs the user out;
     * a network failure throws [IOException].
     */
    suspend fun accessToken(rejected: String? = null): String? {
        val auth = authorization ?: return null
        return lock.withLock {
            val current = tokens ?: return@withLock null
            val stale = rejected != null && rejected == current.accessToken
            if (!stale && current.freshAt(clock())) return@withLock current.accessToken
            val renewed =
                try {
                    auth.refresh(current)
                } catch (_: SpotifyAuthRejected) {
                    tokens = null
                    clearQuietly()
                    mutableAccount.value = StreamingAccount.Failed(SignInProblem.EXPIRED)
                    return@withLock null
                }
            tokens = renewed
            try {
                withContext(io) { store.write(renewed) }
            } catch (_: IOException) {
                // The renewed tokens still work for this run; the next launch signs in again.
                clearQuietly()
            }
            renewed.accessToken
        }
    }

    override suspend fun signOut() {
        pending = null
        lock.withLock {
            tokens = null
            mutableAccount.value =
                try {
                    withContext(io) { store.clear() }
                    StreamingAccount.SignedOut
                } catch (_: IOException) {
                    StreamingAccount.Failed(SignInProblem.STORAGE)
                }
        }
    }

    private suspend fun clearQuietly() {
        try {
            withContext(io) { store.clear() }
        } catch (_: IOException) {
            // Nothing more to do: the key is gone or the file is unreadable either way.
        }
    }
}
