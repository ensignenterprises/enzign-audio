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
 * Account actions and the application [scope] run on the main thread. Web API calls
 * can ask for a token from a background thread.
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
        MutableStateFlow(if (authorization == null) StreamingAccount.Unavailable else StreamingAccount.Restoring)
    override val account = mutableAccount.asStateFlow()

    private val lock = Mutex()
    private val refreshLock = Mutex()
    private var tokens: SpotifyTokens? = null
    private var pending: PendingSignIn? = null
    private var redeeming: PendingSignIn? = null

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
                    mutableAccount.compareAndSet(StreamingAccount.Restoring, unreadable)
                    return
                }
            val restored = if (saved == null) StreamingAccount.SignedOut else StreamingAccount.SignedIn
            if (mutableAccount.compareAndSet(StreamingAccount.Restoring, restored)) tokens = saved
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
        val auth = authorization
        val current = account.value
        if (auth == null || (current != StreamingAccount.SignedOut && current !is StreamingAccount.Failed)) return null
        val request = PendingSignIn.create()
        pending = request
        mutableAccount.value = StreamingAccount.SigningIn
        return auth.authorizeUrl(request).toString()
    }

    /** Handles the redirect back from Spotify. Anything that isn't the answer to our open sign-in is ignored. */
    fun complete(redirect: String): Boolean {
        val auth = authorization
        val request = pending
        if (auth == null || request == null) return false
        return when (val answer = auth.parseRedirect(redirect, request)) {
            SpotifyRedirect.Foreign -> false
            is SpotifyRedirect.Refused -> {
                pending = null
                val problem = if (answer.error == "access_denied") SignInProblem.DENIED else SignInProblem.REJECTED
                mutableAccount.value = StreamingAccount.Failed(problem)
                true
            }
            is SpotifyRedirect.Code -> {
                pending = null
                redeeming = request
                scope.launch { redeem(auth, answer.code, request) }
                true
            }
        }
    }

    /** The app came back to the front. If the browser closed without an answer, the sign-in was cancelled. */
    fun browserReturned() {
        if (pending != null) {
            pending = null
            mutableAccount.value = StreamingAccount.SignedOut
        }
    }

    private suspend fun redeem(
        auth: SpotifyAuthorization,
        code: String,
        request: PendingSignIn,
    ) {
        val fresh =
            try {
                auth.exchange(code, request)
            } catch (_: SpotifyAuthRejected) {
                finishRedemption(request, StreamingAccount.Failed(SignInProblem.REJECTED))
                return
            } catch (_: IOException) {
                finishRedemption(request, StreamingAccount.Failed(SignInProblem.NETWORK))
                return
            }
        lock.withLock {
            if (redeeming !== request) return@withLock
            val outcome =
                try {
                    withContext(io) { store.write(fresh) }
                    tokens = fresh
                    StreamingAccount.SignedIn
                } catch (_: IOException) {
                    clearQuietly()
                    StreamingAccount.Failed(SignInProblem.STORAGE)
                }
            finishRedemption(request, outcome)
        }
    }

    private fun finishRedemption(
        request: PendingSignIn,
        outcome: StreamingAccount,
    ) {
        if (redeeming !== request) return
        redeeming = null
        mutableAccount.value = outcome
    }

    /**
     * A current access token, or null when signed out. Pass the token Spotify just turned
     * down as [rejected] to force a refresh. A refresh Spotify refuses signs the user out;
     * a network failure throws [IOException].
     */
    suspend fun accessToken(rejected: String? = null): String? {
        val auth = authorization ?: return null
        return refreshLock.withLock {
            val current =
                lock.withLock {
                    tokens.takeIf { account.value == StreamingAccount.SignedIn }
                } ?: return@withLock null
            val stale = rejected != null && rejected == current.accessToken
            if (!stale && current.freshAt(clock())) return@withLock current.accessToken
            refresh(auth, current)
        }
    }

    private suspend fun refresh(
        auth: SpotifyAuthorization,
        current: SpotifyTokens,
    ): String? {
        // Sign-out can delete credentials while the network request is still pending.
        val renewed =
            try {
                auth.refresh(current)
            } catch (_: SpotifyAuthRejected) {
                null
            }
        return lock.withLock {
            if (tokens !== current || account.value != StreamingAccount.SignedIn) return@withLock null
            tokens = renewed
            if (renewed == null) {
                clearQuietly()
                mutableAccount.compareAndSet(StreamingAccount.SignedIn, StreamingAccount.Failed(SignInProblem.EXPIRED))
                return@withLock null
            }
            try {
                withContext(io) { store.write(renewed) }
            } catch (_: IOException) {
                // The renewed tokens still work for this run; the next launch signs in again.
                clearQuietly()
            }
            renewed.accessToken.takeIf { account.value == StreamingAccount.SignedIn }
        }
    }

    /** The app finishes deletion even if the user leaves the page. */
    fun requestSignOut() {
        scope.launch { signOut() }
    }

    override suspend fun signOut() {
        if (authorization == null || account.value == StreamingAccount.SigningOut) return
        mutableAccount.value = StreamingAccount.SigningOut
        pending = null
        redeeming = null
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
            // The account can still leave its in-memory state if storage is unavailable.
        }
    }
}
