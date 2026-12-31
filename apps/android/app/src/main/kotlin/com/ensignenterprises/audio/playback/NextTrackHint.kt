package com.ensignenterprises.audio.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/**
 * Tells the server which tracks come next, if it has to convert them. A smaller
 * copy can take longer to make than a short song lasts, so while data is saved
 * the server hears of two. It ignores a track that needs nothing.
 */
internal class NextTrackHint(
    private val savesData: () -> Boolean = { false },
    private val downloaded: (String) -> Boolean = { false },
    private val request: (List<String>) -> Unit,
) : Player.Listener {
    private var asked = emptyList<String>()
    private var saved = false

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (player.isPlaying) update(player)
    }

    internal fun update(player: Player) {
        val saves = savesData()
        // What was asked for at home was another copy.
        if (saves != saved) asked = emptyList()
        saved = saves
        val wanted = player.following(if (saves) 2 else 1).filter { needsCopy(it, saves) }.map { it.mediaId }
        // Asking for one again is cheap, and the server may have dropped it for another player.
        if (!asked.containsAll(wanted)) request(wanted)
        asked = wanted
    }

    private fun needsCopy(
        item: MediaItem,
        saves: Boolean,
    ): Boolean {
        val uri = item.requestMetadata.mediaUri ?: return false
        val converted = saves || uri.getQueryParameter("formats") == AAC_FORMAT
        return converted && uri.getQueryParameter("voice") == null && !downloaded(uri.toString())
    }
}

internal fun Player.following(count: Int): List<MediaItem> =
    generateSequence(nextMediaItemIndex) {
        currentTimeline.getNextWindowIndex(it, repeatMode, shuffleModeEnabled)
    }.takeWhile { it != C.INDEX_UNSET && it < mediaItemCount }.take(count).map(::getMediaItemAt).toList()
