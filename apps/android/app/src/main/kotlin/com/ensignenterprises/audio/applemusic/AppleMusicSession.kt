package com.ensignenterprises.audio.applemusic

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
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
 * The phone's Apple Music sign-in. Apple's sign-in screen, inside the Apple Music app,
 * gives a Music User Token that is sealed on this phone and deleted on sign-out. With no
 * [sdk] or [developerToken] (a build without the publisher's MusicKit SDK and key) the
 * account stays [StreamingAccount.Unavailable].
 *
 * Account actions and the application [scope] run on the main thread.
 */
@Suppress("TooManyFunctions")
internal class AppleMusicSession(
    private val sdk: AppleMusicSdk?,
    private val developerToken: String?,
    private val store: AppleMusicTokenStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : StreamingService {
    private val configured = sdk != null && !developerToken.isNullOrBlank()
    private val mutableAccount =
        MutableStateFlow(if (configured) StreamingAccount.Restoring else StreamingAccount.Unavailable)
    override val account = mutableAccount.asStateFlow()

    private val lock = Mutex()

    @Volatile private var userToken: String? = null
    private var launcher: ActivityResultLauncher<Intent>? = null
    var stopPlayback: () -> Unit = { sdk?.pause() }

    init {
        if (configured) scope.launch { restore() }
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
            if (mutableAccount.compareAndSet(StreamingAccount.Restoring, restored)) {
                userToken = saved
                sdk?.tokensChanged()
            }
        }
    }

    /** The user's Music User Token while signed in, for MusicKit and the Apple Music API. */
    fun userToken(): String? = userToken.takeIf { account.value == StreamingAccount.SignedIn }

    override fun signIn(context: Context) {
        val activity = context as? ComponentActivity
        if (activity == null || !beginSignIn()) return
        val intent = developerToken?.let { sdk?.signInIntent(it) }
        if (intent == null) {
            mutableAccount.value = StreamingAccount.Failed(SignInProblem.REJECTED)
        } else {
            launch(activity, intent)
        }
    }

    private fun launch(
        activity: ComponentActivity,
        intent: Intent,
    ) {
        launcher?.unregister()
        val registered =
            activity.activityResultRegistry.register(
                SIGN_IN_KEY,
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                launcher?.unregister()
                launcher = null
                complete(sdk?.grant(result.data) ?: AppleMusicGrant.Failed)
            }
        launcher = registered
        try {
            registered.launch(intent)
        } catch (_: ActivityNotFoundException) {
            registered.unregister()
            launcher = null
            mutableAccount.value = StreamingAccount.Failed(SignInProblem.NEEDS_APP)
        }
    }

    /** Moves to signing in; false when this phone can't sign in now. */
    internal fun beginSignIn(): Boolean {
        val current = account.value
        val ready = configured && (current == StreamingAccount.SignedOut || current is StreamingAccount.Failed)
        if (!ready) return false
        val installed = sdk?.appInstalled() == true
        mutableAccount.value =
            if (installed) StreamingAccount.SigningIn else StreamingAccount.Failed(SignInProblem.NEEDS_APP)
        return installed
    }

    /** Handles the answer of Apple's sign-in screen. Answers that arrive when no sign-in is open are ignored. */
    internal fun complete(grant: AppleMusicGrant) {
        if (account.value != StreamingAccount.SigningIn) return
        when (grant) {
            is AppleMusicGrant.Token -> scope.launch { save(grant.value) }
            AppleMusicGrant.Cancelled -> mutableAccount.value = StreamingAccount.SignedOut
            AppleMusicGrant.NoSubscription -> mutableAccount.value = StreamingAccount.Failed(SignInProblem.DENIED)
            AppleMusicGrant.Failed -> mutableAccount.value = StreamingAccount.Failed(SignInProblem.REJECTED)
        }
    }

    private suspend fun save(token: String) {
        lock.withLock {
            if (account.value != StreamingAccount.SigningIn) return
            mutableAccount.value =
                try {
                    withContext(io) { store.write(token) }
                    if (account.value != StreamingAccount.SigningIn) return
                    userToken = token
                    StreamingAccount.SignedIn
                } catch (_: IOException) {
                    clearQuietly()
                    StreamingAccount.Failed(SignInProblem.STORAGE)
                }
            // MusicKit reads the token during this call, and userToken() has it only once signed in.
            sdk?.tokensChanged()
        }
    }

    /** Apple turned the user's token down: it was revoked or expired, so the user signs in again. */
    fun tokenRejected(rejected: String) {
        scope.launch {
            lock.withLock {
                if (userToken != rejected || account.value != StreamingAccount.SignedIn) return@withLock
                userToken = null
                disconnectPlayer()
                clearQuietly()
                mutableAccount.value = StreamingAccount.Failed(SignInProblem.EXPIRED)
            }
        }
    }

    /** The app finishes deletion even if the user leaves the page. */
    fun requestSignOut() {
        scope.launch { signOut() }
    }

    override suspend fun signOut() {
        if (!configured || account.value == StreamingAccount.SigningOut) return
        mutableAccount.value = StreamingAccount.SigningOut
        lock.withLock {
            userToken = null
            disconnectPlayer()
            mutableAccount.value =
                try {
                    withContext(io) { store.clear() }
                    StreamingAccount.SignedOut
                } catch (_: IOException) {
                    StreamingAccount.Failed(SignInProblem.STORAGE)
                }
        }
    }

    /** Even an unavailable SDK must not prevent removal of either saved token. */
    @Suppress("TooGenericExceptionCaught")
    private fun disconnectPlayer() {
        try {
            stopPlayback()
        } catch (_: RuntimeException) {
            // Continue with token removal even if the controller is no longer usable.
        }
        try {
            sdk?.tokensChanged()
        } catch (_: RuntimeException) {
            // The store also removes the SDK's own persisted credentials.
        }
    }

    private suspend fun clearQuietly() {
        try {
            withContext(io) { store.clear() }
        } catch (_: IOException) {
            // The account can still leave its in-memory state if storage is unavailable.
        }
    }

    private companion object {
        const val SIGN_IN_KEY = "apple-music-sign-in"
    }
}
