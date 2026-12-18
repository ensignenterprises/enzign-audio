package com.ensignenterprises.audio.playback

internal data class NowPlaying(
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = 0,
    val progress: MpvProgress = MpvProgress(),
    val paused: Boolean = false,
    val failed: Boolean = false,
    val speed: Float = 1f,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffle: Boolean = false,
    val order: List<Int> = entries.indices.toList(),
    val seekBase: Long = 0,
) {
    val entry get() = entries.getOrNull(index)
    val track get() = entry?.track
    val hasNext get() = nextIndex(1) != null
    val hasPrevious get() = nextIndex(-1) != null
    val active get() = track != null && !failed && !progress.ended

    fun nextIndex(direction: Int, automatic: Boolean = false): Int? {
        if (entry == null) return null
        if (automatic && repeat == RepeatMode.ONE) return index
        val next = order.indexOf(index) + direction
        return order.getOrNull(next) ?: if (repeat == RepeatMode.ALL) order[next.mod(order.size)] else null
    }

    fun endsBook(): Boolean {
        val book = entry?.item?.bookId ?: return false
        val next = nextIndex(1, automatic = true)
        return next == null || entries[next].item.bookId != book
    }

    fun withEntries(items: List<QueueEntry>, selected: Int): NowPlaying =
        copy(entries = items, index = selected, order = items.indices.toList(), shuffle = false)

    fun sharedProgress(timeline: PlaybackTimeline): PlaybackProgress = PlaybackProgress(
        timeline = timeline,
        itemIndex = index,
        positionMs = progress.position,
        durationMs = track?.durationMs ?: 0,
        seekable = progress.ready || (paused && track != null),
        showPlay = paused || !active,
        failed = failed,
        commands = commands,
        shuffle = shuffle,
        repeat = repeat,
        speed = speed,
        hasNext = hasNext,
        hasPrevious = hasPrevious,
        buffering = active && !paused && (!progress.ready || progress.buffering),
    )

    private companion object {
        val commands = PlaybackCommand.entries.toSet()
    }
}
