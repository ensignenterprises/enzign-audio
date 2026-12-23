package com.ensignenterprises.audio.playback

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.SessionCommand
import com.ensignenterprises.audio.platform.ShelfPreferences

@OptIn(UnstableApi::class)
internal class Media3LocalQueue(
    private val player: ExoPlayer,
    preferences: ShelfPreferences,
) : Player.Listener {
    private val store = LocalQueueStore(preferences)
    private var tracks = emptyList<LocalPlaybackTrack>()
    private var order: List<Int>? = null
    private var lastTrack: LocalPlaybackTrack? = null
    private var lastPlayedAtMs = 0L
    private var wasPlaying = false
    private var applying = false

    fun restore() {
        store.active?.let { kind -> store.queue(kind)?.let { load(it) } }
    }

    fun switch(kind: QueueKind): Boolean {
        val current = player.currentMediaItem?.queueKind
        val target = store.queue(kind)?.takeIf { kind != current } ?: return false
        save()
        load(target)
        player.prepare()
        player.play()
        return true
    }

    private fun load(queue: LocalPlaybackQueue) {
        val cursor = queue.cursor
        applying = true
        try {
            player.pause()
            player.stop()
            val items =
                queue.entries().map { it.media3Item() }.map { item ->
                    item.buildUpon().setUri(item.requestMetadata.mediaUri).build()
                }
            player.setMediaItems(items, cursor.index, if (cursor.finished) 0L else cursor.positionMs)
            cursor.shuffleOrder?.let {
                player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(it.toIntArray(), System.nanoTime()))
            }
            player.shuffleModeEnabled = cursor.shuffleOrder != null
            player.repeatMode = cursor.repeat.media3Mode
            player.setPlaybackSpeed(cursor.speed)
            tracks = queue.tracks
            order = cursor.shuffleOrder
            lastTrack = tracks[cursor.index]
            lastPlayedAtMs = cursor.lastPlayedAtMs
            wasPlaying = false
        } finally {
            applying = false
        }
        save()
    }

    override fun onTimelineChanged(
        timeline: Timeline,
        reason: Int,
    ) {
        if (!applying && reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
            tracks =
                (0 until player.mediaItemCount).map { index ->
                    player.getMediaItemAt(index).localTrack() ?: return
                }
            order = null
            // Another queue may replace an edited one before the player reports
            // its events. onPositionDiscontinuity then needs the edit.
            val kind = tracks.firstOrNull()?.let { if (it.track.bookId == null) QueueKind.MUSIC else QueueKind.SPOKEN }
            if (kind == null || kind == store.active) save()
        }
    }

    override fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        if (playWhenReady && !applying && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            rewind()
        }
    }

    private fun rewind() {
        val entry = tracks.getOrNull(player.currentMediaItemIndex) ?: return
        if (entry != lastTrack || entry.track.bookId == null) return
        val now = System.currentTimeMillis()
        val position = player.currentPosition.coerceAtLeast(0)
        val at = cursor(position, lastPlayedAtMs).rewoundPosition(now)
        if (at < position) {
            lastPlayedAtMs = 0
            player.seekTo(at)
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (applying || reason != Player.DISCONTINUITY_REASON_REMOVE) return
        val oldKind = oldPosition.mediaItem?.queueKind ?: return
        val newKind = newPosition.mediaItem?.queueKind
        if (newKind != null && newKind != oldKind && store.active == oldKind) {
            store.queue(oldKind)?.let { previous ->
                val at =
                    previous.cursor.copy(
                        positionMs = oldPosition.positionMs.coerceAtLeast(0),
                        lastPlayedAtMs = if (wasPlaying) System.currentTimeMillis() else previous.cursor.lastPlayedAtMs,
                    )
                store.save(oldKind, previous.copy(cursor = at))
            }
        }
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        if (applying) return
        if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && player.isPlaying) rewind()
        if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)) order = null
        if (events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
            )
        ) {
            save()
        }
    }

    fun save() {
        val entry = tracks.getOrNull(player.currentMediaItemIndex)
        if (entry == null) {
            if (player.mediaItemCount == 0) store.clearActive()
            wasPlaying = false
            return
        }
        val sameTrack = lastTrack == entry
        val sameBook = entry.track.bookId != null && entry.track.bookId == lastTrack?.track?.bookId
        val sameListeningContext = sameTrack || sameBook
        if (!sameListeningContext) lastPlayedAtMs = 0
        lastTrack = entry
        if (player.isPlaying || (wasPlaying && sameListeningContext)) lastPlayedAtMs = System.currentTimeMillis()
        wasPlaying = player.isPlaying
        val kind = if (entry.track.bookId == null) QueueKind.MUSIC else QueueKind.SPOKEN
        if (player.shuffleModeEnabled && order == null) order = player.currentTimeline.shuffledIndices()
        store.save(kind, LocalPlaybackQueue(tracks, cursor(player.currentPosition.coerceAtLeast(0), lastPlayedAtMs)))
    }

    private fun cursor(
        positionMs: Long,
        heardAt: Long,
    ): LocalPlaybackCursor =
        LocalPlaybackCursor(
            player.currentMediaItemIndex,
            positionMs,
            player.repeatMode.sharedRepeatMode,
            player.playbackParameters.speed,
            order.takeIf { player.shuffleModeEnabled },
            heardAt,
            finished = player.playbackState == Player.STATE_ENDED,
        )
}

private val MediaItem.queueKind: QueueKind
    get() = if (mediaMetadata.extras?.getString(BOOK_ID) == null) QueueKind.MUSIC else QueueKind.SPOKEN

internal val switchQueueCommand = SessionCommand("com.ensignenterprises.audio.switchQueue", Bundle.EMPTY)
internal const val QUEUE_KIND = "queueKind"

internal val RepeatMode.media3Mode: Int
    get() =
        when (this) {
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }

internal val Int.sharedRepeatMode: RepeatMode
    get() =
        when (this) {
            Player.REPEAT_MODE_ONE -> RepeatMode.ONE
            Player.REPEAT_MODE_ALL -> RepeatMode.ALL
            else -> RepeatMode.OFF
        }
