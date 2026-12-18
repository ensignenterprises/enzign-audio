package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.platform.ShelfPreferences

internal class DesktopLocalQueue(preferences: ShelfPreferences) {
    private val store = LocalQueueStore(preferences)
    private var entries = emptyList<QueueEntry>()
    private var tracks = emptyList<LocalPlaybackTrack>()
    private var lastPlayedAtMs = 0L
    private var lastSaveMs = 0L

    fun restore(kind: QueueKind? = store.active): NowPlaying? {
        val queue = kind?.let(store::queue) ?: return null
        val cursor = queue.cursor
        entries = queue.entries()
        tracks = queue.tracks
        lastPlayedAtMs = cursor.lastPlayedAtMs
        return NowPlaying(
            entries = entries,
            index = cursor.index,
            progress = MpvProgress(position = cursor.positionMs, ended = cursor.finished),
            paused = true,
            speed = cursor.speed,
            repeat = cursor.repeat,
            shuffle = cursor.shuffleOrder != null,
            order = cursor.shuffleOrder ?: entries.indices.toList(),
        )
    }

    fun resetActivity() {
        lastPlayedAtMs = 0
    }

    fun resumePosition(state: NowPlaying): Long {
        if (state.progress.ended) return 0L
        val position = state.progress.position
        if (state.entry?.item?.bookId == null) return position
        val rewind = cursor(state).rewoundPosition(System.currentTimeMillis())
        if (rewind < position) lastPlayedAtMs = 0
        return rewind
    }

    fun advanced(state: NowPlaying) {
        lastPlayedAtMs = System.currentTimeMillis()
        if (lastPlayedAtMs - lastSaveMs >= SAVE_INTERVAL_MS) save(state)
    }

    fun save(state: NowPlaying) {
        val item = state.entry?.item ?: return
        if (entries !== state.entries) {
            entries = state.entries
            tracks = entries.map(QueueEntry::localTrack)
        }
        store.save(item.queueKind, LocalPlaybackQueue(tracks, cursor(state)))
        lastSaveMs = System.currentTimeMillis()
    }

    fun clearActive() = store.clearActive()

    private fun cursor(state: NowPlaying): LocalPlaybackCursor =
        LocalPlaybackCursor(
            state.index,
            state.progress.position,
            state.repeat,
            state.speed,
            state.order.takeIf { state.shuffle },
            lastPlayedAtMs,
            finished = state.progress.ended,
        )
}

private const val SAVE_INTERVAL_MS = 5000L
