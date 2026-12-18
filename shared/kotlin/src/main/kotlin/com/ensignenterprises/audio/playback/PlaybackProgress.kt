package com.ensignenterprises.audio.playback

import java.util.Locale

@Suppress("LongParameterList")
internal data class PlaybackProgress(
    val timeline: PlaybackTimeline = PlaybackTimeline(),
    val itemIndex: Int = 0,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val seekable: Boolean = false,
    val showPlay: Boolean = true,
    val failed: Boolean = false,
    val commands: Set<PlaybackCommand> = emptySet(),
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val speed: Float = 1f,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val buffering: Boolean = false,
) {
    val item get() = timeline.items.getOrNull(itemIndex)
    val isBook get() = item?.bookId != null
    val artworkKey get() = item?.let { artworkKey(it.id, it.albumId, it.bookId) }
    val coverTitle get() = item?.collection ?: title
    val title get() = item?.title.orEmpty()
    val artist get() = item?.artist?.takeIf { it.isNotBlank() }
    val canSeek get() = seekable && PlaybackCommand.SEEK in commands
    val queueRemainingMs: Long
        get() = ((trackRemainingMs(positionMs) + timeline.upcomingDuration(itemIndex, shuffle)) / speed).toLong()

    fun trackRemainingMs(position: Long): Long = (durationMs - position.coerceIn(0, durationMs)).coerceAtLeast(0)

    val fraction get() = if (durationMs > 0) positionMs.coerceAtMost(durationMs).toFloat() / durationMs else 0f
}

@Suppress("MagicNumber")
internal fun playbackTime(positionMs: Long): String {
    val seconds = positionMs / 1000
    val hours = seconds / 3600
    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
    }
}

internal fun artworkKey(
    track: String,
    album: String?,
    book: String?,
): String =
    when {
        book != null -> "book/$book"
        album != null -> "album/$album"
        else -> "track/$track"
    }
