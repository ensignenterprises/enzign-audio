package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class NowPlaying(
    val tracks: List<LibraryTrack> = emptyList(),
    val index: Int = 0,
    val progress: PlaybackProgress = PlaybackProgress(),
    val paused: Boolean = false,
    val failed: Boolean = false,
) {
    val track get() = tracks.getOrNull(index)
    val hasNext get() = index + 1 < tracks.size
    val active get() = track != null && !failed && !progress.ended
}

/** Commands, progress events and handle destruction run on the same worker. */
internal class PlaybackQueue(private val connection: DeviceConnection) : Closeable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val mutable = MutableStateFlow(NowPlaying())
    val state = mutable.asStateFlow()
    private var current: NowPlaying
        get() = mutable.value
        set(value) { mutable.value = value }
    private var engine: PlaybackEngine? = null

    init {
        worker.scheduleWithFixedDelay({ guarded { tick() } }, 0, 150, TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        val progress = engine?.poll() ?: return
        if (progress.ended && current.hasNext) {
            start(current.tracks, current.index + 1)
        } else {
            if (progress.ended) release()
            current = current.copy(progress = progress)
        }
    }

    private fun start(tracks: List<LibraryTrack>, index: Int) {
        val track = tracks.getOrNull(index) ?: return
        release()
        current = NowPlaying(tracks, index)
        engine = PlaybackEngine(MediaStream(connection, track.mediaUrl))
    }

    fun play(tracks: List<LibraryTrack>, index: Int) = submit { start(tracks, index) }
    fun next() = submit { start(current.tracks, current.index + 1) }
    fun previous() = submit { start(current.tracks, (current.index - 1).coerceAtLeast(0)) }
    fun stop() = submit {
        release()
        current = NowPlaying()
    }

    fun toggle(paused: Boolean? = null) = submit {
        if (!current.active) {
            if (paused != true) start(current.tracks, current.index)
        } else {
            val value = paused ?: !current.paused
            engine?.pause(value)
            current = current.copy(paused = value)
        }
    }

    fun seek(position: Long, trackId: String? = state.value.track?.id) = submit {
        val track = current.track ?: return@submit
        if (track.id == trackId && current.progress.ready) engine?.seek(position.coerceIn(0, track.durationMs))
    }

    private fun guarded(command: () -> Unit) {
        try {
            command()
            return
        } catch (_: Exception) {
            // A rejected media request or decoder error must not kill the queue.
        } catch (_: LinkageError) {
            // Native library unavailable.
        }
        release()
        current = current.copy(failed = true)
    }

    @Synchronized
    private fun submit(command: () -> Unit) {
        if (!worker.isShutdown) worker.execute { guarded(command) }
    }

    private fun release() {
        engine?.close()
        engine = null
    }

    fun closeFor(previous: DeviceConnection) {
        if (connection !== previous) return
        close()
        if (!worker.awaitTermination(10, TimeUnit.SECONDS)) throw IOException("Playback could not stop")
    }

    @Synchronized
    override fun close() {
        if (worker.isShutdown) return
        worker.execute { release() }
        worker.shutdown()
    }
}
