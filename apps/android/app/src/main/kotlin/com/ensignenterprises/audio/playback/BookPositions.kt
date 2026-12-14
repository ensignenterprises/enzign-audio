package com.ensignenterprises.audio.playback

import android.content.SharedPreferences
import androidx.media3.common.Player
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.PART_PREFIX
import com.ensignenterprises.audio.progress.POSITION_PREFIX
import com.ensignenterprises.audio.progress.UPDATED_PREFIX

internal const val BOOK_ID = "com.ensignenterprises.audio.bookId"

// Owned by the media service so closing the library doesn't stop recording progress.
internal class BookPositions(
    private val preferences: SharedPreferences,
    private val saved: (BookPosition) -> Unit = {},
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
        val position = player.currentPosition.coerceAtLeast(0)
        val now = System.currentTimeMillis()
        preferences
            .edit()
            .putString(PART_PREFIX + book, if (finished) "" else item.mediaId)
            .putLong(POSITION_PREFIX + book, if (finished) 0L else position)
            .putLong(UPDATED_PREFIX + book, now)
            .apply()
        saved(BookPosition(book, item.mediaId, position, now, player.playbackParameters.speed, finished))
    }
}
