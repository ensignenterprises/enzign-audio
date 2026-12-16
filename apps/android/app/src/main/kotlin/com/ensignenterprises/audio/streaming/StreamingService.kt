package com.ensignenterprises.audio.streaming

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/** Where a streaming account stands on this phone. */
internal sealed interface StreamingAccount {
    /** This build can't sign in: the publisher's keys or the provider's SDK are missing. */
    data object Unavailable : StreamingAccount

    data object Restoring : StreamingAccount

    data object SignedOut : StreamingAccount

    /** The provider's sign-in page is open, or its answer is being redeemed. */
    data object SigningIn : StreamingAccount

    data object SignedIn : StreamingAccount

    data object SigningOut : StreamingAccount

    data class Failed(
        val problem: SignInProblem,
    ) : StreamingAccount
}

internal enum class SignInProblem {
    /** The user said no, or the provider doesn't let this account in (for example a development-mode app). */
    DENIED,

    /** The provider couldn't be reached. */
    NETWORK,

    /** The provider answered, but not in a way we could use. */
    REJECTED,

    /** The service ended the sign-in, so the user must sign in again. */
    EXPIRED,

    /** There's no browser on this phone to sign in with. */
    NO_BROWSER,

    /** The saved sign-in couldn't be read, written or deleted on this phone. */
    STORAGE,

    /** Signing in needs the provider's own app, which isn't installed. */
    NEEDS_APP,
}

/**
 * A streaming service the user signs in to on this phone (ADR 0017). The phone talks to
 * the service directly; its tokens stay in this phone's secure storage and never reach
 * the user's server or us.
 */
internal interface StreamingService {
    val account: StateFlow<StreamingAccount>

    /** Opens the provider's sign-in page from [context], which must be an activity. */
    fun signIn(context: Context)

    /** Deletes this phone's tokens for the service. */
    suspend fun signOut()
}
