package com.ensignenterprises.audio.applemusic

import android.content.Intent

/** What Apple's sign-in screen answered. */
internal sealed interface AppleMusicGrant {
    /** The Music User Token, which only this phone keeps. */
    class Token(
        val value: String,
    ) : AppleMusicGrant {
        override fun toString() = "Token(…)"
    }

    data object Cancelled : AppleMusicGrant

    /** The account has no Apple Music subscription, or it ran out. */
    data object NoSubscription : AppleMusicGrant

    data object Failed : AppleMusicGrant
}

/** Which kind of catalogue container a row plays. */
internal enum class AppleMusicKind { ALBUM, PLAYLIST }

/**
 * Apple's MusicKit for Android, which only builds given the publisher's copy of the SDK
 * (src/appleMusic) have. Everything that touches the SDK goes through here, so the rest
 * of the app builds and is tested without it.
 */
internal interface AppleMusicSdk {
    /** Whether the Apple Music app, which signs the user in, is installed. */
    fun appInstalled(): Boolean

    /** The intent that opens Apple's sign-in, or null if MusicKit can't start here. */
    fun signInIntent(developerToken: String): Intent?

    fun grant(data: Intent?): AppleMusicGrant

    /** Starts playing a catalogue album or playlist; false when MusicKit couldn't start. */
    fun play(
        kind: AppleMusicKind,
        catalogId: String,
    ): Boolean

    fun pause()

    fun resume()

    /** Tells MusicKit that the user's token changed or was deleted. */
    fun tokensChanged()
}
