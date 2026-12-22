package com.ensignenterprises.audio.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@OptIn(UnstableApi::class)
@Suppress("TooManyFunctions")
internal class Media3Engine(
    private val player: Player,
) : PlaybackEngine,
    Player.Listener {
    private var nativeTimeline: Timeline? = null
    private var timeline = PlaybackTimeline()
    private val mutable = MutableStateFlow(currentProgress())
    override val progress = mutable.asStateFlow()

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) = update()

    fun update() {
        mutable.value = currentProgress()
    }

    override fun currentProgress(): PlaybackProgress {
        val current = player.currentTimeline
        if (nativeTimeline !== current) {
            nativeTimeline = current
            timeline = current.sharedTimeline()
        }
        return PlaybackProgress(
            timeline = timeline,
            itemIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it > 0 } ?: player.currentMediaItem?.catalogDurationMs ?: 0,
            seekable = player.isCurrentMediaItemSeekable,
            showPlay = Util.shouldShowPlayButton(player),
            failed = player.playerError != null && !player.playWhenReady,
            commands = commands.filterValues(player::isCommandAvailable).keys,
            shuffle = player.shuffleModeEnabled,
            repeat = player.repeatMode.sharedRepeatMode,
            speed = player.playbackParameters.speed,
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
            buffering =
                player.playWhenReady &&
                    (player.playbackState == Player.STATE_BUFFERING || player.playerError != null),
        )
    }

    override fun togglePlayback() {
        Util.handlePlayPauseButtonAction(player)
    }

    override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

    override fun seekTo(
        index: Int,
        positionMs: Long,
    ) = player.seekTo(index, positionMs)

    override fun seekToNextMediaItem() = skip(player.nextMediaItemIndex, player::seekToNextMediaItem)

    override fun seekToPreviousMediaItem() = skip(player.previousMediaItemIndex, player::seekToPreviousMediaItem)

    private fun skip(
        index: Int,
        default: () -> Unit,
    ) {
        if (index == C.INDEX_UNSET || !player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
            default()
            return
        }
        val book =
            player.currentMediaItem
                ?.mediaMetadata
                ?.extras
                ?.getString(BOOK_ID)
        val resume = player.getMediaItemAt(index).storyResume(fromBook = book)
        if (resume == null) default() else player.seekTo(index + resume.partOffset, resume.positionMs)
    }

    override fun setPlaybackSpeed(speed: Float) = player.setPlaybackSpeed(speed)

    override fun setShuffle(enabled: Boolean) {
        player.shuffleModeEnabled = enabled
    }

    override fun setRepeat(repeat: RepeatMode) {
        player.repeatMode = repeat.media3Mode
    }

    override fun switchQueue(kind: QueueKind) {
        (player as? MediaController)?.sendCustomCommand(
            switchQueueCommand,
            Bundle().apply { putString(QUEUE_KIND, kind.storageKey) },
        )
    }

    override fun loadQueue(queue: QueueStart) {
        val indices = queue.entries.indices
        val order = if (queue.shuffle) indices.shuffleFrom(queue.index) else indices.toList()
        val items = order.map { queue.entries[it].media3Item() }
        // The service checkpoints on every settings event. Replace the items before
        // changing speed, repeat or shuffle so the outgoing queue keeps its settings.
        player.setMediaItems(items, if (queue.shuffle) 0 else queue.index, queue.positionMs ?: C.TIME_UNSET)
        val canSetSpeed = player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
        queue.speed?.takeIf { canSetSpeed && it != player.playbackParameters.speed }?.let(::setPlaybackSpeed)
        if (player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) setShuffle(false)
        if (player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) queue.repeat?.let(::setRepeat)
        player.prepare()
        player.play()
    }

    /** The service applies [CleanVoices] to every file it is given. */
    override fun reload(positionMs: Long) {
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        if (items.isEmpty()) return
        player.setMediaItems(items, player.currentMediaItemIndex, positionMs)
        player.prepare()
    }

    override fun insertMusic(
        entry: QueueEntry,
        next: Boolean,
    ) {
        if (player.shuffleModeEnabled) setShuffle(false)
        if (next) {
            player.addMediaItem(player.currentMediaItemIndex + 1, entry.media3Item())
        } else {
            player.addMediaItem(entry.media3Item())
        }
    }

    override fun moveMediaItem(
        from: Int,
        to: Int,
    ) = player.moveMediaItem(from, to)

    override fun removeMediaItem(index: Int) = player.removeMediaItem(index)

    private companion object {
        val commands =
            mapOf(
                PlaybackCommand.PLAY_PAUSE to Player.COMMAND_PLAY_PAUSE,
                PlaybackCommand.SEEK to Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                PlaybackCommand.SEEK_ITEM to Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                PlaybackCommand.NEXT to Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                PlaybackCommand.PREVIOUS to Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                PlaybackCommand.SPEED to Player.COMMAND_SET_SPEED_AND_PITCH,
                PlaybackCommand.SHUFFLE to Player.COMMAND_SET_SHUFFLE_MODE,
                PlaybackCommand.REPEAT to Player.COMMAND_SET_REPEAT_MODE,
                PlaybackCommand.EDIT_QUEUE to Player.COMMAND_CHANGE_MEDIA_ITEMS,
            )
    }
}
