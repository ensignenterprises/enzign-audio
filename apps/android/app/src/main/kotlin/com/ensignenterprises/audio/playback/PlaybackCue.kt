package com.ensignenterprises.audio.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline

internal data class PlaybackCue(
    val mediaItemIndex: Int,
    val title: String,
    val positionMs: Long = 0,
)

internal fun Timeline.playbackCues(
    book: Boolean,
    shuffle: Boolean,
): List<PlaybackCue> =
    buildList {
        val window = Timeline.Window()
        var index = getFirstWindowIndex(shuffle)
        while (index != C.INDEX_UNSET) {
            val metadata = getWindow(index, window).mediaItem.mediaMetadata
            val title = metadata.title?.toString().orEmpty()
            val starts = if (book) metadata.extras?.getLongArray(CHAPTER_STARTS) else null
            val titles = if (book) metadata.extras?.getStringArrayList(CHAPTER_TITLES) else null
            if (starts == null || starts.firstOrNull() != 0L) add(PlaybackCue(index, title))
            starts?.forEachIndexed { chapter, start ->
                val chapterTitle = titles?.getOrNull(chapter)?.ifBlank { title } ?: title
                add(PlaybackCue(index, chapterTitle, start))
            }
            index = getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
        }
    }

internal fun List<PlaybackCue>.currentCueIndex(
    mediaItemIndex: Int,
    positionMs: Long,
): Int = indexOfLast { it.mediaItemIndex == mediaItemIndex && it.positionMs <= positionMs }
