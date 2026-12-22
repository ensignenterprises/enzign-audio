package com.ensignenterprises.audio.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** The service and the full player share this on the main thread, even with the screen off. */
@OptIn(UnstableApi::class)
internal class SleepTimer(
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : Player.Listener,
    SleepControl {
    private var engine: ExoPlayer? = null
    private var job: Job? = null
    private var boundary = false
    private var chapter = false

    /** The file whose chapter or end the timer waits for. */
    private var file: MediaItem? = null
    override var label by mutableStateOf<String?>(null)
        private set

    fun attach(player: ExoPlayer?) {
        cancel()
        engine?.removeListener(this)
        engine = player
        player?.addListener(this)
    }

    override fun cancel() {
        job?.cancel()
        job = null
        if (boundary) engine?.pauseAtEndOfMediaItems = false
        boundary = false
        label = null
    }

    override fun minutes(count: Int) {
        val player = engine ?: return
        cancel()
        val deadline = now() + TimeUnit.MINUTES.toMillis(count.toLong())
        job =
            CoroutineScope(Dispatchers.Main.immediate).launch {
                var remaining = deadline - now()
                while (remaining > 0) {
                    label = playbackTime(remaining)
                    delay(minOf(remaining, SECOND))
                    remaining = deadline - now()
                }
                player.pause()
                cancel()
            }
    }

    override fun endOfChapter(book: Boolean) {
        val player = engine ?: return
        cancel()
        boundary = true
        chapter = book
        file = player.currentMediaItem
        label = if (book) "Chapter end" else "Track end"
        player.pauseAtEndOfMediaItems = true
        if (book) watchChapter(player)
    }

    private fun watchChapter(player: ExoPlayer) {
        val cues = player.currentTimeline.playbackCues(book = true, shuffle = false)
        val index = player.currentMediaItemIndex
        val next = cues.getOrNull(cues.currentCueIndex(index, player.currentPosition) + 1)
        if (next?.mediaItemIndex != index) return
        job =
            CoroutineScope(Dispatchers.Main.immediate).launch {
                while (player.currentPosition < next.positionMs) delay(CHAPTER_CHECK)
                player.pause()
                cancel()
            }
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        val kept = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK || mediaItem.isOtherVersionOf(file)
        if (mediaItem == null || (boundary && !kept)) cancel() else file = mediaItem
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (boundary && chapter && reason == Player.DISCONTINUITY_REASON_SEEK) {
            job?.cancel()
            engine?.let(::watchChapter)
        }
    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        if (boundary && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) cancel()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) cancel()
    }

    private companion object {
        const val SECOND = 1000L
        const val CHAPTER_CHECK = 100L
    }
}

/** Clean up voice reopens a file in place. Choosing a chapter opens the same version of it, somewhere else. */
private fun MediaItem?.isOtherVersionOf(other: MediaItem?): Boolean {
    if (this == null || mediaId != other?.mediaId) return false
    return localConfiguration?.uri != other.localConfiguration?.uri
}
