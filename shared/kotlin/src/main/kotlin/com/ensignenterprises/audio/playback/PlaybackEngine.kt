package com.ensignenterprises.audio.playback

import kotlinx.coroutines.flow.StateFlow

/** A paired library's one playback owner, backed by its native player. */
@Suppress("TooManyFunctions")
internal interface PlaybackEngine {
    val progress: StateFlow<PlaybackProgress>

    fun currentProgress(): PlaybackProgress = progress.value

    fun togglePlayback()

    fun seekTo(positionMs: Long)

    fun seekTo(
        index: Int,
        positionMs: Long,
    )

    fun seekToNextMediaItem()

    fun seekToPreviousMediaItem()

    fun setPlaybackSpeed(speed: Float)

    fun setShuffle(enabled: Boolean)

    fun setRepeat(repeat: RepeatMode)

    fun loadQueue(queue: QueueStart)

    fun switchQueue(kind: QueueKind) = Unit

    /** Opens the current file again at a position, after its story changed in [CleanVoices]. */
    fun reload(positionMs: Long)

    fun insertMusic(
        entry: QueueEntry,
        next: Boolean,
    )

    fun moveMediaItem(
        from: Int,
        to: Int,
    )

    fun removeMediaItem(index: Int)
}

internal enum class PlaybackCommand { PLAY_PAUSE, SEEK, SEEK_ITEM, NEXT, PREVIOUS, SPEED, SHUFFLE, REPEAT, EDIT_QUEUE }

internal enum class RepeatMode { OFF, ONE, ALL }

internal data class PlaybackSession(
    val engine: PlaybackEngine? = null,
    val failed: Boolean = false,
)
