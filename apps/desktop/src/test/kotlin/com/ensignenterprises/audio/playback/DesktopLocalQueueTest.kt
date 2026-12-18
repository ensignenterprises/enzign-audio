package com.ensignenterprises.audio.playback

import com.ensignenterprises.audio.api.models.LibraryChapter
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.platform.DesktopPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopLocalQueueTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun restoresBothModesPausedAndPreservesTheChoiceAmongDuplicateTracks() {
        val path = folder.root.toPath().resolve(playbackPreferencesKey("profile-a"))
        val store = DesktopLocalQueue(DesktopPreferences(path))
        val first = track("one").musicEntry(PairedOrigin)
        val second = track("two").musicEntry(PairedOrigin)
        val music = NowPlaying(
            listOf(first, second, first),
            index = 2,
            progress = MpvProgress(position = 31_000),
            repeat = RepeatMode.ALL,
            shuffle = true,
            order = listOf(1, 2, 0),
        )
        store.save(music)
        val spokenEntry = track("part").copy(chapters = listOf(LibraryChapter("Chapter", 1400, 80_000)))
            .bookEntry(PairedOrigin, "book", "Work", "Author")
            .copy(storyResume = StoryResume(0, 20_000))
        val spoken = NowPlaying(
            listOf(spokenEntry),
            progress = MpvProgress(position = 22_000),
            speed = 1.5f,
        )
        store.resetActivity()
        store.save(spoken)

        val reopened = DesktopLocalQueue(DesktopPreferences(path))
        val restoredSpoken = requireNotNull(reopened.restore())
        assertTrue(restoredSpoken.paused)
        assertEquals(22_000L, restoredSpoken.progress.position)
        assertEquals(1.5f, restoredSpoken.speed, 0f)
        assertEquals(spokenEntry.item, restoredSpoken.entry?.item)
        assertEquals(StoryResume(0, 20_000), restoredSpoken.entry?.storyResume)

        val restoredMusic = requireNotNull(reopened.restore(QueueKind.MUSIC))
        assertTrue(restoredMusic.paused)
        assertTrue(restoredMusic.shuffle)
        assertFalse(restoredMusic.progress.ready)
        assertEquals(RepeatMode.ALL, restoredMusic.repeat)
        assertEquals(2, restoredMusic.index)
        assertEquals(listOf(1, 2, 0), restoredMusic.order)
        assertEquals(31_000L, restoredMusic.progress.position)

        val secondProfile = folder.root.toPath().resolve(playbackPreferencesKey("profile-b"))
        assertNull(DesktopLocalQueue(DesktopPreferences(secondProfile)).restore())
    }

    @Test
    fun spokenRewindsOnceAfterFiveMinutesAndStaysInTheCurrentPart() {
        val cursor = LocalPlaybackCursor(0, 25_000, RepeatMode.OFF, 1f, lastPlayedAtMs = 1000)
        assertEquals(25_000L, cursor.rewoundPosition(300_999))
        assertEquals(20_000L, cursor.rewoundPosition(301_000))
        assertEquals(0L, cursor.copy(positionMs = 2000).rewoundPosition(301_000))

        val path = folder.root.toPath().resolve("playback")
        val preferences = DesktopPreferences(path)
        val entry = track("part").bookEntry(PairedOrigin, "work", "Work", null)
        val queue = LocalPlaybackQueue(listOf(entry.localTrack()), cursor)
        LocalQueueStore(preferences).save(QueueKind.SPOKEN, queue)
        val playback = DesktopLocalQueue(DesktopPreferences(path))
        val restored = requireNotNull(playback.restore())
        assertEquals(20_000L, playback.resumePosition(restored))
        assertEquals(25_000L, playback.resumePosition(restored))
    }

    @Test
    fun remainingTimeUsesActualShuffledOrderAndPlaybackRate() {
        val items = listOf(70_000L, 50_000L, 120_000L).mapIndexed { index, duration ->
            PlaybackItem("part-$index", "Part $index", durationMs = duration)
        }
        val progress = PlaybackProgress(
            timeline = PlaybackTimeline(items, listOf(1, 0, 2)),
            itemIndex = 0,
            positionMs = 10_000,
            durationMs = 70_000,
            speed = 2f,
            shuffle = true,
        )
        assertEquals(90_000L, progress.queueRemainingMs)
    }

    @Test
    fun seriesTimeSkipsAlreadyHeardPartsOnlyWhenEnteringTheNextBook() {
        val tracks = listOf(
            PlaybackItem("a", "First", bookId = "one", durationMs = 10_000),
            PlaybackItem("b", "Next", bookId = "two", durationMs = 20_000, storyResume = StoryResume(1, 5000)),
            PlaybackItem("c", "Last", bookId = "two", durationMs = 30_000, storyResume = StoryResume(0, 5000)),
        )
        val timeline = PlaybackTimeline(tracks)
        assertEquals(25_000.0, timeline.upcomingDuration(0, false), 0.0)
        assertEquals(30_000.0, timeline.upcomingDuration(1, false), 0.0)
    }

    private fun track(id: String) = LibraryTrack(id, "/fixture.wav", id, 80_000, "wav", false, emptyList())
}
