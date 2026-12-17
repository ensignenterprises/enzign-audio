package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryBook
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.api.models.PlaybackQueue
import com.ensignenterprises.audio.api.models.QueueSnapshot
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.progress.BookPosition
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedQueueModeTest {
    private val spoken = track("part", "book")
    private val music = track("song")

    @Test
    fun handoffDoesNotTurnASpokenFileInAPlaylistIntoBookPlayback() {
        val source = RecordingPlayer()
        source.playTracks(listOf(spoken, music), 0, PairedOrigin)

        val snapshot = source.snapshotQueue()
        val target = RecordingPlayer()
        target.resumeQueue(PlaybackQueue(snapshot, listOf(spoken, music)))

        assertEquals(QueueSnapshot.Mode.standard, snapshot.mode)
        assertTrue(
            target.progress.value.timeline.items
                .all { it.music },
        )
        assertNull(
            target.progress.value.item
                ?.bookId,
        )
    }

    @Test
    fun folderQueuesResumeTheSelectedFileAndRetainSeparateBookIdsOnHandoff() {
        val second = track("next", "second")
        val stories =
            listOf(
                LibraryBookDetail(LibraryBook("book", "First story", 1, 1000, false), listOf(spoken)),
                LibraryBookDetail(LibraryBook("second", "Second story", 1, 1000, false), listOf(second)),
            )
        val source = RecordingPlayer()
        val saved = BookPosition("second", "next", 250, 500, rate = 1.2f)
        source.loadQueue(storyFolderQueue(stories, 1, mapOf(saved.bookId to saved)))
        val snapshot = source.snapshotQueue()
        val target = RecordingPlayer()
        target.resumeQueue(PlaybackQueue(snapshot, listOf(spoken, second)))

        assertEquals(QueueSnapshot.Mode.spoken, snapshot.mode)
        assertNull(snapshot.bookId)
        assertEquals(
            listOf("book", "second"),
            target.progress.value.timeline.items
                .map { it.bookId },
        )
        assertEquals(
            "next",
            target.progress.value.item
                ?.id,
        )
        assertEquals(250L, target.progress.value.positionMs)
        assertEquals(1.2f, target.progress.value.speed, 0f)
    }

    @Test
    fun aLegacySnapshotUsesItsExplicitBookIdAndOtherwisePlaysAsAPlaylist() {
        val snapshot = QueueSnapshot(listOf(spoken.id), 0, 0, 1f, QueueSnapshot.RepeatMode.off)
        val target = RecordingPlayer()
        target.resumeQueue(PlaybackQueue(snapshot, listOf(spoken)))
        assertNull(
            target.progress.value.item
                ?.bookId,
        )
        target.resumeQueue(PlaybackQueue(snapshot.copy(bookId = spoken.bookId), listOf(spoken)))
        assertEquals(
            "book",
            target.progress.value.item
                ?.bookId,
        )
    }

    private fun track(
        id: String,
        bookId: String? = null,
    ): LibraryTrack = LibraryTrack(id, "/media/$id", id, 1000, "aac", false, emptyList(), bookId = bookId)

    private class RecordingPlayer : PlaybackEngine {
        override val progress = MutableStateFlow(PlaybackProgress())

        override fun loadQueue(queue: QueueStart) {
            progress.value =
                PlaybackProgress(
                    timeline = PlaybackTimeline(queue.entries.map { it.item }),
                    itemIndex = queue.index,
                    positionMs = queue.positionMs ?: 0,
                    repeat = queue.repeat ?: RepeatMode.OFF,
                    speed = queue.speed ?: 1f,
                )
        }

        override fun togglePlayback() = Unit

        override fun seekTo(positionMs: Long) = Unit

        override fun seekTo(
            index: Int,
            positionMs: Long,
        ) = Unit

        override fun seekToNextMediaItem() = Unit

        override fun seekToPreviousMediaItem() = Unit

        override fun setPlaybackSpeed(speed: Float) = Unit

        override fun setShuffle(enabled: Boolean) = Unit

        override fun setRepeat(repeat: RepeatMode) = Unit

        override fun insertMusic(
            entry: QueueEntry,
            next: Boolean,
        ) = Unit

        override fun moveMediaItem(
            from: Int,
            to: Int,
        ) = Unit

        override fun removeMediaItem(index: Int) = Unit
    }
}
