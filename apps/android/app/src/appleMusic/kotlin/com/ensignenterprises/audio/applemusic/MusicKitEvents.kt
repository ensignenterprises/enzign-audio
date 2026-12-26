package com.ensignenterprises.audio.applemusic

import android.util.Log
import com.apple.android.music.playback.controller.MediaPlayerController
import com.apple.android.music.playback.model.MediaPlayerException
import com.apple.android.music.playback.model.PlaybackState
import com.apple.android.music.playback.model.PlayerQueueItem
import com.apple.android.music.playback.queue.PlaybackModeContainer
import com.apple.android.music.playback.queue.PlaybackQueueItemsAdded

/** MusicKit reports playback and its errors only to a listener. This passes on what the page shows. */
@Suppress("TooManyFunctions")
internal class MusicKitEvents(
    private val tell: (AppleMusicEvent) -> Unit,
) : MediaPlayerController.Listener {
    override fun onPlaybackStateChanged(
        controller: MediaPlayerController,
        previousState: Int,
        currentState: Int,
    ) = tell(if (currentState == PlaybackState.PLAYING) AppleMusicEvent.Playing else AppleMusicEvent.Paused)

    override fun onPlaybackError(
        controller: MediaPlayerController,
        error: MediaPlayerException,
    ) {
        Log.w(TAG, "MusicKit playback error ${error.type}: ${error.cause?.javaClass?.simpleName}")
        // MusicKit retries a dropped connection by itself.
        val retrying = error.type == MediaPlayerException.TYPE_IO
        tell(AppleMusicEvent.Failed(problem(error.type), error.type, retrying))
    }

    private fun problem(type: Int) =
        when (type) {
            MediaPlayerException.TYPE_IO, MediaPlayerException.TYPE_FAILED_CONNECTION -> AppleMusicPlayProblem.NETWORK
            MediaPlayerException.TYPE_USER_SUBSCRIPTION_INVALID -> AppleMusicPlayProblem.SUBSCRIPTION
            MediaPlayerException.TYPE_MUSIC_USER_TOKEN_ERROR -> AppleMusicPlayProblem.SIGN_IN
            MediaPlayerException.TYPE_PLAYBACK_LEASE -> AppleMusicPlayProblem.OTHER_DEVICE
            MediaPlayerException.TYPE_EXPLICIT_VERIFY_AGE -> AppleMusicPlayProblem.AGE
            else -> AppleMusicPlayProblem.UNKNOWN
        }

    override fun onPlayerStateRestored(controller: MediaPlayerController) = Unit

    override fun onPlaybackStateUpdated(controller: MediaPlayerController) = Unit

    override fun onBufferingStateChanged(
        controller: MediaPlayerController,
        buffering: Boolean,
    ) = Unit

    override fun onCurrentItemChanged(
        controller: MediaPlayerController,
        previous: PlayerQueueItem?,
        current: PlayerQueueItem?,
    ) = Unit

    override fun onItemEnded(
        controller: MediaPlayerController,
        item: PlayerQueueItem?,
        endPosition: Long,
    ) = Unit

    override fun onMetadataUpdated(
        controller: MediaPlayerController,
        item: PlayerQueueItem?,
    ) = Unit

    override fun onPlaybackQueueChanged(
        controller: MediaPlayerController,
        items: List<PlayerQueueItem>?,
    ) = Unit

    override fun onPlaybackQueueItemsAdded(
        controller: MediaPlayerController,
        added: PlaybackQueueItemsAdded?,
    ) = Unit

    override fun onPlaybackModeChanged(
        controller: MediaPlayerController,
        mode: PlaybackModeContainer?,
    ) = Unit

    override fun onPlaybackRepeatModeChanged(
        controller: MediaPlayerController,
        mode: Int,
    ) = Unit

    override fun onPlaybackShuffleModeChanged(
        controller: MediaPlayerController,
        mode: Int,
    ) = Unit

    private companion object {
        const val TAG = "AppleMusic"
    }
}
