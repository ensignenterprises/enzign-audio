package com.ensignenterprises.audio.playback

import android.content.SharedPreferences
import androidx.media3.common.Player

internal const val BOOK_ID = "com.ensignenterprises.audio.bookId"

// Owned by the media service so closing the library doesn't stop recording progress.
internal class BookPositions(
    private val preferences: SharedPreferences,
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
        val finished = player.playbackState == Player.STATE_ENDED
        preferences
            .edit()
            .putString("part/book/$book", if (finished) "" else item.mediaId)
            .putLong("position/book/$book", if (finished) 0L else player.currentPosition.coerceAtLeast(0))
            .apply()
    }
}
