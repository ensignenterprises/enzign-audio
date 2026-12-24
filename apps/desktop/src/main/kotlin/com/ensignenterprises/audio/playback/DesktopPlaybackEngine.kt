package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owns the audible libmpv track and its paused successor, on one worker. */
internal class DesktopPlaybackEngine(
    private val connection: DeviceConnection,
    preferences: ShelfPreferences,
    queuePreferences: ShelfPreferences = preferences,
) : PlaybackEngine, Closeable {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var native: MpvTrack? = null
    private val cleanVoices = CleanVoices(queuePreferences)
    private val nextTrack = DesktopNextTrack(connection, cleanVoices)
    private val local = DesktopLocalQueue(queuePreferences)
    private val recovery = PlaybackRecovery()
    private var retryAt: Long? = null
    private val bookProgress = DesktopBookProgress(connection.progress, preferences)
    private val mutable = MutableStateFlow(NowPlaying())
    val state = mutable.asStateFlow()
    private var timeline = PlaybackTimeline()
    private val shared = MutableStateFlow(PlaybackProgress())
    override val progress = shared.asStateFlow()
    val progressUploader get() = bookProgress.uploader
    val plays = DesktopRecentPlays(preferences)
    val sleep = DesktopSleepTimer(this)
    private var current: NowPlaying
        get() = mutable.value
        set(value) {
            val previous = mutable.value
            if (previous.entries !== value.entries || previous.order !== value.order) {
                timeline = PlaybackTimeline(value.entries.map { it.item.copy(storyResume = it.storyResume) }, value.order)
            }
            mutable.value = value
            shared.value = value.sharedProgress(timeline)
        }

    init {
        submit { local.restore()?.let { current = it } }
        worker.scheduleWithFixedDelay({ guarded(::tick) }, 0, 150, TimeUnit.MILLISECONDS)
    }

    private fun tick() {
        val now = monotonicMs()
        if (retryAt != null) {
            sleep.tick(current)
            val whenDue = retryAt
            if (whenDue != null && now >= whenDue) {
                retryAt = null
                open(current, current.progress.position, paused = false)
            }
            return
        }
        val polled = native?.poll()
        val before = current.progress.position
        val positions = if (polled?.ready == true) polled else polled?.copy(position = before)
        if (positions?.ended == true) {
            bookProgress.save(current, finished = current.endsBook())
            advance(sleep.atTrackEnd())
        } else if (positions != null) {
            val priorSeeks = current.progress.seeks
            current = current.copy(progress = positions.copy(seeks = current.seekBase + positions.seeks))
            if (current.progress.seeks > priorSeeks) {
                sleep.retarget(current)
                bookProgress.save(current)
                local.save(current)
            }
            if (!current.paused) {
                if (recovery.stalled(now, positions.position, positions.ready)) {
                    interrupted()
                    return
                }
                if (positions.ready && positions.position > before) {
                    local.advanced(current)
                    plays.heard(timeline, current.index)
                }
                if (positions.ready) nextTrack.update(current)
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
            local.save(current)
        }
    }

    private fun start(state: NowPlaying, position: Long = 0, paused: Boolean = false) {
        if (state.entry == null) return
        retryAt = null
        recovery.reset()
        plays.interrupted()
        release()
        current = state.copy(
            progress = MpvProgress(position = position, seeks = current.progress.seeks),
            paused = paused,
            failed = false,
            seekBase = current.progress.seeks,
        )
        open(current, position, paused)
        local.save(current)
    }

    private fun open(state: NowPlaying, position: Long, paused: Boolean) {
        val entry = state.entry ?: return
        val prepared = nextTrack.take(entry, position, state.speed)
        native = prepared ?: Preparation(entry, position, state.speed).open(connection, cleanVoices, paused)
        if (prepared != null && !paused) prepared.pause(false)
    }

    private fun interrupted() {
        release()
        nextTrack.clear()
        val state = current
        val delay = if (state.paused) null else recovery.retryDelayMs()
        retryAt = delay?.let { monotonicMs() + it }
        current = state.copy(
            progress = state.progress.copy(ready = false),
            paused = state.paused || delay == null,
            failed = !state.paused && delay == null,
            seekBase = state.progress.seeks,
        )
        local.save(current)
    }

    override fun loadQueue(queue: QueueStart) = submit {
        bookProgress.save(current)
        local.save(current)
        local.resetActivity()
        nextTrack.clear()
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

    override fun switchQueue(kind: QueueKind) = submit {
        if (kind == current.entry?.item?.queueKind) return@submit
        bookProgress.save(current)
        local.save(current)
        val restored = local.restore(kind) ?: return@submit
        sleep.cancel()
        nextTrack.clear()
        start(restored, local.resumePosition(restored))
    }

    override fun reload(positionMs: Long) = submit {
        nextTrack.clear()
        val duration = current.track?.durationMs ?: return@submit
        start(current, positionMs.coerceIn(0, duration), current.paused)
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
        local.save(current)
        retryAt = null
        recovery.reset()
        nextTrack.clear()
        release()
        sleep.clearBoundary()
        current = NowPlaying()
    }

    override fun togglePlayback() = toggle()

    fun toggle(paused: Boolean? = null) = submit { setPaused(paused ?: (current.active && !current.paused)) }

    internal fun pauseForSleep() = setPaused(true)

    private fun setPaused(paused: Boolean) {
        if (paused && current.paused) return
        if (paused) {
            retryAt = null
            recovery.reset()
            native?.pause(true)
            plays.interrupted()
            current = current.copy(paused = true)
            bookProgress.save(current)
            local.save(current)
        } else {
            val position = local.resumePosition(current)
            if (native == null || !current.active || position != current.progress.position) {
                start(current, position)
            } else {
                native?.pause(false)
                current = current.copy(paused = false)
                recovery.reset()
            }
        }
    }

    override fun seekTo(positionMs: Long) = seek(positionMs)

    fun seek(position: Long, trackId: String? = state.value.track?.id) = submit {
        if (current.track?.id == trackId) seekWithin(position)
    }

    override fun seekTo(index: Int, positionMs: Long) = submit {
        if (index == current.index) seekWithin(positionMs) else select(index, positionMs)
    }

    private fun seekWithin(position: Long) {
        val track = current.track ?: return
        val target = position.coerceIn(0, track.durationMs)
        recovery.reset()
        if (current.progress.ready) {
            native?.seek(target)
        } else if (current.paused) {
            release()
            current = current.copy(progress = MpvProgress(position = target), failed = false)
            local.save(current)
        } else {
            start(current, target)
        }
    }

    private fun select(index: Int, positionMs: Long) {
        val track = current.entries.getOrNull(index)?.track ?: return
        bookProgress.save(current)
        val paused = current.paused
        if (track.bookId != current.track?.bookId) local.resetActivity()
        if (native == null && paused) {
            current = current.copy(
                index = index,
                progress = MpvProgress(position = positionMs.coerceIn(0, track.durationMs)),
                failed = false,
            )
            local.save(current)
            return
        }
        start(current.copy(index = index), positionMs.coerceIn(0, track.durationMs), paused)
        sleep.retarget(current)
    }

    override fun setPlaybackSpeed(speed: Float) = submit {
        require(speed in MIN_RATE..MAX_RATE)
        native?.speed(speed)
        current = current.copy(speed = speed)
        local.save(current)
    }

    override fun setShuffle(enabled: Boolean) = submit {
        if (enabled != current.shuffle) {
            val indices = current.entries.indices
            current = current.copy(shuffle = enabled, order = if (enabled) indices.shuffleFrom(current.index) else indices.toList())
            local.save(current)
        }
    }

    override fun setRepeat(repeat: RepeatMode) = submit {
        current = current.copy(repeat = repeat)
        local.save(current)
    }

    override fun insertMusic(entry: QueueEntry, next: Boolean) = submit {
        if (current.entry?.item?.music != true) return@submit
        val entries = current.entries.toMutableList()
        entries.add(if (next) current.index + 1 else entries.size, entry)
        current = current.withEntries(entries, current.index)
        local.save(current)
    }

    override fun moveMediaItem(from: Int, to: Int) = submit {
        val state = current
        if (state.shuffle || state.entry?.item?.music != true || from !in state.entries.indices || to !in state.entries.indices) return@submit
        val entries = state.entries.toMutableList()
        val selected = entries[state.index]
        entries.add(to, entries.removeAt(from))
        current = state.withEntries(entries, entries.indexOfFirst { it === selected })
        local.save(current)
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
                retryAt = null
                nextTrack.clear()
                release()
                sleep.clearBoundary()
                current = updated.copy(progress = MpvProgress(ended = true))
            }
            else -> start(updated, paused = state.paused)
        }
        if (entries.isEmpty()) local.clearActive() else local.save(current)
    }

    private fun guarded(command: () -> Unit) {
        try {
            command()
        } catch (_: StreamInterrupted) {
            interrupted()
        } catch (_: Exception) {
            fail()
        } catch (_: LinkageError) {
            fail()
        }
    }

    private fun fail() {
        retryAt = null
        nextTrack.clear()
        release()
        current = current.copy(failed = true, paused = true, progress = current.progress.copy(ready = false))
        local.save(current)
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
                local.save(current)
            } finally {
                nextTrack.clear()
                release()
            }
        }
        worker.shutdown()
    }
}

private fun monotonicMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
