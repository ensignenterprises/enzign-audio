package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owns exactly one libmpv track. All decoder and queue commands run on one worker. */
internal class DesktopPlaybackEngine(
    private val connection: DeviceConnection,
    preferences: ShelfPreferences,
) : PlaybackEngine, Closeable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var native: MpvTrack? = null
    private val bookProgress = DesktopBookProgress(connection.progress, preferences)
    private val mutable = MutableStateFlow(NowPlaying())
    val state = mutable.asStateFlow()
    private var timeline = PlaybackTimeline()
    private val shared = MutableStateFlow(PlaybackProgress())
    override val progress = shared.asStateFlow()
    val progressUploader get() = bookProgress.uploader
    val sleep = DesktopSleepTimer(this)
    private var current: NowPlaying
        get() = mutable.value
        set(value) {
            val previous = mutable.value
            if (previous.entries !== value.entries || previous.order !== value.order) {
                timeline = PlaybackTimeline(value.entries.map(QueueEntry::item), value.order)
            }
            mutable.value = value
            shared.value = value.sharedProgress(timeline)
        }

    init {
        worker.scheduleWithFixedDelay({ guarded(::tick) }, 0, 150, TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        val polled = native?.poll()
        val positions = if (polled?.ready == true) polled else polled?.copy(position = current.progress.position)
        if (positions?.ended == true) {
            bookProgress.save(current, finished = current.endsBook())
            advance(sleep.atTrackEnd())
        } else if (positions != null) {
            val priorSeeks = current.progress.seeks
            current = current.copy(progress = positions.copy(seeks = current.seekBase + positions.seeks))
            if (current.progress.seeks > priorSeeks) {
                sleep.retarget(current)
                bookProgress.save(current)
            }
            sleep.tick(current)
            bookProgress.periodic(current)
        } else {
            sleep.tick(current)
        }
    }

    private fun advance(pauseAtBoundary: Boolean) {
        val state = current
        val next = state.nextIndex(1, automatic = true)
        if (next != null) {
            val resume = state.entries.storyResume(state.index, next)
            start(state.copy(index = next + (resume?.partOffset ?: 0)), resume?.positionMs ?: 0, paused = pauseAtBoundary)
        } else {
            release()
            current = state.copy(progress = state.progress.copy(ended = true, ready = false))
        }
    }

    private fun start(state: NowPlaying, position: Long = 0, paused: Boolean = false) {
        val entry = state.entries.getOrNull(state.index) ?: return
        release()
        current = state.copy(
            progress = MpvProgress(position = position, seeks = current.progress.seeks),
            paused = paused,
            failed = false,
            seekBase = current.progress.seeks,
        )
        native = MpvTrack(
            MediaStream(connection, entry.url),
            options = MpvStart(position, paused, state.speed, trackMultiplier(entry.track.gainDb ?: 0.0)),
        )
    }

    override fun loadQueue(queue: QueueStart) = submit {
        bookProgress.save(current)
        sleep.clearBoundary()
        val order = if (queue.shuffle) queue.entries.indices.shuffleFrom(queue.index) else queue.entries.indices.toList()
        start(
            NowPlaying(
                entries = queue.entries,
                index = queue.index,
                shuffle = queue.shuffle,
                order = order,
                repeat = queue.repeat ?: current.repeat,
                speed = queue.speed ?: current.speed,
            ),
            queue.positionMs ?: 0,
        )
    }

    override fun seekToNextMediaItem() = submit { skip(1) }

    override fun seekToPreviousMediaItem() = submit { skip(-1) }

    private fun skip(direction: Int) {
        val next = current.nextIndex(direction) ?: return
        val resume = current.entries.storyResume(current.index, next)
        select(next + (resume?.partOffset ?: 0), resume?.positionMs ?: 0)
    }

    fun stop() = submit {
        bookProgress.save(current)
        release()
        sleep.clearBoundary()
        current = NowPlaying()
    }

    override fun togglePlayback() = toggle()

    fun toggle(paused: Boolean? = null) = submit { setPaused(paused ?: (current.active && !current.paused)) }

    internal fun pauseForSleep() = setPaused(true)

    private fun setPaused(paused: Boolean) {
        if (!current.active) {
            if (!paused) start(current)
        } else {
            native?.pause(paused)
            current = current.copy(paused = paused)
            if (paused) bookProgress.save(current)
        }
    }

    override fun seekTo(positionMs: Long) = seek(positionMs)

    fun seek(position: Long, trackId: String? = state.value.track?.id) = submit {
        val track = current.track ?: return@submit
        if (track.id == trackId && current.progress.ready) {
            native?.seek(position.coerceIn(0, track.durationMs))
        }
    }

    override fun seekTo(index: Int, positionMs: Long) = submit {
        if (index == current.index && current.progress.ready) {
            val duration = current.track?.durationMs ?: return@submit
            native?.seek(positionMs.coerceIn(0, duration))
        } else {
            select(index, positionMs)
        }
    }

    private fun select(index: Int, positionMs: Long) {
        val track = current.entries.getOrNull(index)?.track ?: return
        bookProgress.save(current)
        val paused = current.paused
        start(current.copy(index = index), positionMs.coerceIn(0, track.durationMs), paused)
        sleep.retarget(current)
    }

    override fun setPlaybackSpeed(speed: Float) = submit {
        require(speed in MIN_RATE..MAX_RATE)
        native?.speed(speed)
        current = current.copy(speed = speed)
    }

    override fun setShuffle(enabled: Boolean) = submit {
        if (enabled != current.shuffle) {
            val indices = current.entries.indices
            current = current.copy(shuffle = enabled, order = if (enabled) indices.shuffleFrom(current.index) else indices.toList())
        }
    }

    override fun setRepeat(repeat: RepeatMode) = submit { current = current.copy(repeat = repeat) }

    override fun insertMusic(entry: QueueEntry, next: Boolean) = submit {
        if (current.entry?.item?.music != true) return@submit
        val entries = current.entries.toMutableList()
        entries.add(if (next) current.index + 1 else entries.size, entry)
        current = current.withEntries(entries, current.index)
    }

    override fun moveMediaItem(from: Int, to: Int) = submit {
        val state = current
        if (state.shuffle || state.entry?.item?.music != true || from !in state.entries.indices || to !in state.entries.indices) return@submit
        val entries = state.entries.toMutableList()
        val selected = entries[state.index]
        entries.add(to, entries.removeAt(from))
        current = state.withEntries(entries, entries.indexOfFirst { it === selected })
    }

    override fun removeMediaItem(index: Int) = submit {
        val state = current
        if (state.entry?.item?.music != true || index !in state.entries.indices) return@submit
        val entries = state.entries.toMutableList().apply { removeAt(index) }
        val order = state.order.filterNot { it == index }.map { if (it > index) it - 1 else it }
        val next = state.nextIndex(1)?.let { if (it > index) it - 1 else it } ?: -1
        val selected = when {
            index < state.index -> state.index - 1
            index > state.index -> state.index
            next in entries.indices -> next
            else -> entries.lastIndex.coerceAtLeast(0)
        }
        val updated = state.copy(entries = entries, index = selected, order = order)
        when {
            index != state.index -> current = updated
            entries.isEmpty() || next !in entries.indices -> {
                release()
                sleep.clearBoundary()
                current = updated.copy(progress = MpvProgress(ended = true))
            }
            else -> start(updated, paused = state.paused)
        }
    }

    private fun guarded(command: () -> Unit) {
        try {
            command()
        } catch (_: Exception) {
            release()
            current = current.copy(failed = true)
        } catch (_: LinkageError) {
            release()
            current = current.copy(failed = true)
        }
    }

    @Synchronized
    internal fun submit(command: () -> Unit) {
        if (!worker.isShutdown) worker.execute { guarded(command) }
    }

    internal fun timerState(): NowPlaying = current

    private fun release() {
        val playing = native
        native = null
        playing?.close()
    }

    fun closeFor(previous: DeviceConnection) {
        if (connection !== previous) return
        close()
        if (!worker.awaitTermination(10, TimeUnit.SECONDS)) throw IOException("Playback could not stop")
    }

    @Synchronized
    override fun close() {
        if (worker.isShutdown) return
        worker.execute {
            try {
                bookProgress.save(current)
            } finally {
                release()
            }
        }
        worker.shutdown()
    }
}
