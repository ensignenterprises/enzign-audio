package com.ensignenterprises.audio.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.savePosition

internal const val BOOK_ID = "com.ensignenterprises.audio.bookId"

// Owned by the media service so closing the library doesn't stop recording progress.
internal class BookPositions(
    private val preferences: ShelfPreferences,
    private val player: Player,
    private val canSave: () -> Boolean = { true },
) : Player.Listener {
    private var rate = 1f

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        rate = playbackParameters.speed
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (events.containsAny(
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
            )
        ) {
            save(player)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
        val book =
            oldPosition.mediaItem
                ?.mediaMetadata
                ?.extras
                ?.getString(BOOK_ID)
        val nextBook =
            newPosition.mediaItem
                ?.mediaMetadata
                ?.extras
                ?.getString(BOOK_ID)
        if (book != null && book != nextBook) {
            preferences.savePosition(
                BookPosition(
                    book,
                    oldPosition.mediaItem?.mediaId.orEmpty(),
                    oldPosition.positionMs.coerceAtLeast(0),
                    System.currentTimeMillis(),
                    rate,
                    finished = true,
                ),
            )
            val resume = newPosition.mediaItem?.storyResume(fromBook = book)
            if (resume != null && (resume.partOffset != 0 || resume.positionMs != newPosition.positionMs)) {
                // ExoPlayer updates its current position immediately when the seek is issued.
                // Apply it before onEvents (or the periodic saver) can record this story.
                player.seekTo(newPosition.mediaItemIndex + resume.partOffset, resume.positionMs)
            }
        }
    }

    fun detach(player: Player) {
        player.removeListener(this)
        save(player)
    }

    fun save(player: Player) {
        val item = player.currentMediaItem?.takeIf { canSave() } ?: return
        val book = item.mediaMetadata.extras?.getString(BOOK_ID) ?: return
        preferences.savePosition(
            BookPosition(
                book,
                item.mediaId,
                player.currentPosition.coerceAtLeast(0),
                System.currentTimeMillis(),
                player.playbackParameters.speed,
                player.playbackState == Player.STATE_ENDED,
            ),
        )
    }
}
