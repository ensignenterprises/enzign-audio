package com.ensignenterprises.audio.playback

internal data class PlaybackCue(
    val mediaItemIndex: Int,
    val title: String,
    val positionMs: Long = 0,
)

internal data class PlaybackItem(
    val id: String,
    val title: String,
    val artist: String? = null,
    val collection: String? = null,
    val albumId: String? = null,
    val bookId: String? = null,
    val chapters: List<PlaybackChapter> = emptyList(),
    val music: Boolean = bookId == null,
    val artistId: String? = null,
    val durationMs: Long = 0,
)

internal data class PlaybackChapter(
    val startMs: Long,
    val title: String,
)

internal data class PlaybackTimeline(
    val items: List<PlaybackItem> = emptyList(),
    val shuffledIndices: List<Int> = items.indices.toList(),
) {
    private val sequentialDuration by lazy { upcomingDurations(items.indices.reversed()) }
    private val shuffledDuration by lazy { upcomingDurations(shuffledIndices.asReversed()) }

    fun upcomingDuration(
        index: Int,
        shuffle: Boolean,
    ): Double = (if (shuffle) shuffledDuration else sequentialDuration).getOrNull(index) ?: 0.0

    private fun upcomingDurations(reverseOrder: Iterable<Int>): DoubleArray {
        var remaining = 0.0
        return DoubleArray(items.size).also { durations ->
            for (index in reverseOrder) {
                durations[index] = remaining
                remaining += items[index].durationMs.coerceAtLeast(0)
            }
        }
    }

    fun playbackCues(
        book: Boolean,
        shuffle: Boolean,
    ): List<PlaybackCue> =
        buildList {
            val order = if (shuffle) shuffledIndices else items.indices
            for (index in order) {
                val item = items[index]
                val chapters = if (book) item.chapters else emptyList()
                if (chapters.firstOrNull()?.startMs != 0L) add(PlaybackCue(index, item.title))
                chapters.forEach { chapter ->
                    add(PlaybackCue(index, chapter.title.ifBlank { item.title }, chapter.startMs))
                }
            }
        }
}

internal fun List<PlaybackCue>.currentCueIndex(
    mediaItemIndex: Int,
    positionMs: Long,
): Int = indexOfLast { it.mediaItemIndex == mediaItemIndex && it.positionMs <= positionMs }
