package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection

/** Warms one following file, paused, once the current file has a head start. */
internal class DesktopNextTrack(private val connection: DeviceConnection, private val cleanVoices: CleanVoices) {
    private var target: Preparation? = null
    private var prepared: MpvTrack? = null

    fun update(state: NowPlaying) {
        if (state.paused) return
        val next = state.nextIndex(1, automatic = true) ?: return clear()
        val resume = state.entries.storyResume(state.index, next)
        val entry = state.entries.getOrNull(next + (resume?.partOffset ?: 0)) ?: return clear()
        val candidate = Preparation(entry, resume?.positionMs ?: 0, state.speed)
        if (candidate == target) {
            poll()
            return
        }
        clear()
        val remaining = state.track?.durationMs?.minus(state.progress.position) ?: return
        val available = state.progress.aheadMs
        if (available < minOf(HEAD_START_MS, (remaining - BUFFER_TOLERANCE_MS).coerceAtLeast(0))) return
        target = candidate
        prepared = runCatching { candidate.open(connection, cleanVoices, paused = true) }.getOrNull()
    }

    fun take(entry: QueueEntry, position: Long, speed: Float): MpvTrack? {
        val track = prepared.takeIf { target == Preparation(entry, position, speed) }
        if (track != null) prepared = null
        clear()
        return track
    }

    fun clear() {
        prepared?.close()
        prepared = null
        target = null
    }

    private fun poll() {
        val track = prepared ?: return
        if (runCatching { track.poll() }.isFailure) {
            track.close()
            prepared = null
        }
    }
}

internal data class Preparation(val entry: QueueEntry, val position: Long, val speed: Float) {
    fun open(connection: DeviceConnection, cleanVoices: CleanVoices, paused: Boolean): MpvTrack =
        MpvTrack(
            MediaStream(connection, cleanVoices.url(entry.url, entry.item.bookId)),
            options = MpvStart(position, paused, speed, trackMultiplier(entry.track.gainDb ?: 0.0)),
        )
}

private const val HEAD_START_MS = 20_000L
private const val BUFFER_TOLERANCE_MS = 1000L
