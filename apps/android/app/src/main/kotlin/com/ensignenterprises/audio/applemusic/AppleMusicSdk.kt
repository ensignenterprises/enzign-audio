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

internal enum class AppleMusicKind { ALBUM, PLAYLIST, SONG }

/** Why MusicKit didn't play. */
internal enum class AppleMusicPlayProblem { NETWORK, SUBSCRIPTION, SIGN_IN, OTHER_DEVICE, AGE, UNSUPPORTED, UNKNOWN }

/** What MusicKit's player reports while it plays, on the main thread. */
internal sealed interface AppleMusicEvent {
    /** Set to play but still loading, so nothing is heard yet. */
    data object Loading : AppleMusicEvent

    data object Playing : AppleMusicEvent

    /** Paused, or stopped at the end of the queue. */
    data object Paused : AppleMusicEvent

    /** The queue moved to this song. */
    data class Song(
        val catalogId: String?,
        val title: String,
        val artist: String,
    ) : AppleMusicEvent

    /** [code] is MusicKit's error type, for a bug report. When [retrying], MusicKit is still trying by itself. */
    data class Failed(
        val problem: AppleMusicPlayProblem,
        val code: Int? = null,
        val retrying: Boolean = false,
    ) : AppleMusicEvent
}

/**
 * Apple's MusicKit for Android, which only builds given the publisher's copy of the SDK
 * (src/appleMusic) have. Everything that touches the SDK goes through here, so the rest
 * of the app builds and is tested without it.
 */
internal interface AppleMusicSdk {
    /** Hears whether what [play] accepted really plays. */
    var onEvent: (AppleMusicEvent) -> Unit

    /** Whether it is audible, not just loading. */
    fun isPlaying(): Boolean

    /** Whether the Apple Music app, which signs the user in, is installed. */
    fun appInstalled(): Boolean

    /** The intent that opens Apple's sign-in, or null if MusicKit can't start here. */
    fun signInIntent(developerToken: String): Intent?

    fun grant(data: Intent?): AppleMusicGrant

    /**
     * Asks for a catalogue album or playlist; [onEvent] tells how it goes. False when MusicKit
     * can't run on this device.
     */
    fun play(
        kind: AppleMusicKind,
        catalogId: String,
    ): Boolean

    /**
     * Plays these catalogue songs in order, as [play] does. MusicKit asks Apple for all of them
     * at once, and Apple answers for at most [MAX_SONGS].
     */
    fun playSongs(catalogIds: List<String>): Boolean

    fun pause()

    fun resume()

    /** Tells MusicKit that the user's token changed or was deleted. */
    fun tokensChanged()

    companion object {
        const val MAX_SONGS = 300
    }
}
