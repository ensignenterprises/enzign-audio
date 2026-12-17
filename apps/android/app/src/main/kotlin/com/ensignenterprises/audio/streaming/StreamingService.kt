package com.ensignenterprises.audio.streaming

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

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
