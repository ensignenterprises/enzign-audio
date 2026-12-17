package com.ensignenterprises.audio.playback

import androidx.media3.common.Player
import com.ensignenterprises.audio.platform.ShelfPreferences
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.savePosition

internal const val BOOK_ID = "com.ensignenterprises.audio.bookId"

// Owned by the media service so closing the library doesn't stop recording progress.
internal class BookPositions(
    private val preferences: ShelfPreferences,
) : Player.Listener {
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

    fun detach(player: Player) {
        player.removeListener(this)
        save(player)
    }

    fun save(player: Player) {
        val item = player.currentMediaItem ?: return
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
