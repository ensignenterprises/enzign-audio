package com.ensignenterprises.audio.playback

import androidx.media3.common.Player
import com.ensignenterprises.audio.progress.PlayLog

/** Records what becomes audible, in the service so that it works with the library closed. */
internal class RecentPlays(
    private val log: PlayLog,
) : Player.Listener {
    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (!player.isPlaying) return
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            player.currentTimeline
                .sharedTimeline()
                .playedEntry(player.currentMediaItemIndex)
                ?.let(log::record)
        }
    }
}
