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
    val storyResume: StoryResume? = null,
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
        var next: Int? = null
        val durations = DoubleArray(items.size)
        for (index in reverseOrder) {
            val following = next
            if (following != null) {
                val entry = items[following]
                val resume = entry.storyResume?.takeIf { entry.bookId != items[index].bookId }
                val target = following + (resume?.partOffset ?: 0)
                val part = items.getOrNull(target) ?: entry
                val offset = resume?.positionMs ?: 0L
                durations[index] = (part.durationMs - offset).coerceAtLeast(0) + durations.getOrElse(target) { 0.0 }
            }
            next = index
        }
        return durations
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
