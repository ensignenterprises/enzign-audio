package com.ensignenterprises.audio.applemusic

import android.content.Context
import com.ensignenterprises.audio.streaming.StreamingAccount
import com.ensignenterprises.audio.streaming.StreamingService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Apple Music on Android, until the publisher adds Apple's MusicKit for Android SDK and a
 * MusicKit developer token (ADR 0017). Apple ships that SDK only behind an Apple Developer
 * sign-in and its licence forbids republishing it, so the repo can't fetch it; a build
 * shows Apple Music as coming soon.
 */
internal object AppleMusicUnavailable : StreamingService {
    override val account: StateFlow<StreamingAccount> = MutableStateFlow(StreamingAccount.Unavailable)

    override fun signIn(context: Context) = Unit

    override suspend fun signOut() = Unit
}
