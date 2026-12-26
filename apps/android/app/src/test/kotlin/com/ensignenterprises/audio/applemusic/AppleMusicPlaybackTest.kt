package com.ensignenterprises.audio.applemusic

import com.ensignenterprises.audio.playback.AudibleOwner
import com.ensignenterprises.audio.playback.AudibleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AppleMusicPlaybackTest {
    private val musicKit = FakeMusicKit()
    private val audible = AudibleOwner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val playback = AppleMusicPlayback(musicKit, audible, scope)
    private val album = AppleMusicItem("l.1", AppleMusicKind.ALBUM, "Album", "Band", null, "1440")
    private val phase get() = playback.nowPlaying.value?.phase

    @After
    fun close() = scope.cancel()

    @Test
    fun playingClaimsTheSpeakerAndAnotherClaimPausesIt() {
        assertTrue(playback.play(album))
        assertEquals(listOf(AppleMusicKind.ALBUM to "1440"), musicKit.played)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertEquals(0, musicKit.pauses)

        audible.claim(AudibleSource.LIBRARY)
        assertEquals(1, musicKit.pauses)
        assertEquals(AppleMusicPhase.Paused, phase)

        playback.togglePause()
        assertEquals(1, musicKit.resumes)
        assertEquals(AudibleSource.APPLE_MUSIC, audible.claims.value?.source)
        assertEquals(AppleMusicPhase.Starting, phase)
    }

    @Test
    fun itemsWithoutACatalogueIdDoNotPlay() {
        assertFalse(playback.play(album.copy(catalogId = null)))
        assertTrue(musicKit.played.isEmpty())
        assertEquals(null, audible.claims.value)
    }

    @Test
    fun itOnlySaysPlayingOnceMusicKitPlays() {
        playback.play(album)
        assertEquals(AppleMusicPhase.Starting, phase)
        // The previous item stopping doesn't pause the new one.
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Starting, phase)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Paused, phase)
    }

    @Test
    fun anErrorAfterMusicKitAcceptedTheItemIsShownAndCanBeRetried() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.SUBSCRIPTION, 10))
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.SUBSCRIPTION, 10), phase)
        playback.togglePause()
        assertEquals(2, musicKit.played.size)
        assertEquals(AppleMusicPhase.Starting, phase)
    }

    private fun song(
        name: String,
        catalogId: String?,
    ) = AppleMusicItem("i.$name", AppleMusicKind.SONG, name, "Ana", "cover-$name", catalogId)

    @Test
    fun aSongPlaysAndThenTheOnesAfterItThatCan() {
        val songs = listOf(song("a", "1"), song("b", "2"), song("upload", null), song("c", "3"), song("b", "2"))
        assertTrue(playback.play(songs, 1))
        assertEquals(listOf(listOf("2", "3", "2")), musicKit.songs)
        assertFalse(playback.play(songs, 2))
        assertFalse(playback.play(emptyList(), 0))
        assertEquals(1, musicKit.songs.size)
    }

    @Test
    fun shuffleKeepsRepeatsSkipsUnavailableSongsAndRetriesTheSameQueue() {
        val songs = listOf(song("a", "1"), song("b", "2"), song("upload", null), song("c", "3"), song("b", "2"))
        assertFalse(playback.shuffle(emptyList()))
        assertFalse(playback.shuffle(listOf(song("upload", null))))
        assertTrue(playback.shuffle(songs, Random(42)))
        val queue = musicKit.songs.single()
        assertEquals(listOf("1", "2", "2", "3"), queue.sorted())
        val current = playback.nowPlaying.value?.item
        assertEquals(queue.first(), current?.catalogId)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.NETWORK))
        playback.togglePause()
        assertEquals(listOf(queue, queue), musicKit.songs)
        playback.play(songs, 0)
        assertEquals(listOf("1", "2", "3", "2"), musicKit.songs.last())
    }

    @Test
    fun shuffleIncludesTheEndOfALongPlaylistBeforeApplyingTheLimit() {
        val songs = List(500) { song("$it", "$it") }
        assertTrue(playback.shuffle(songs, Random(42)))
        val queue = musicKit.songs.single()
        assertEquals(AppleMusicSdk.MAX_SONGS, queue.distinct().size)
        assertTrue(queue.any { it.toInt() >= AppleMusicSdk.MAX_SONGS })
    }

    @Test
    fun aLongPlaylistAsksForNoMoreSongsThanAppleAnswers() {
        playback.play(List(500) { song("$it", "$it") }, 100)
        assertEquals((100 until 400).map { "$it" }, musicKit.songs.single())
    }

    @Test
    fun theSongTheQueueReachesIsShownAndARetryStartsAtTheTappedOne() {
        val songs = listOf(song("a", "1"), song("b", "2"))
        playback.play(songs, 0)
        musicKit.onEvent(AppleMusicEvent.Playing)
        musicKit.onEvent(AppleMusicEvent.Song("2", "b", "Ana"))
        assertEquals(songs[1], playback.nowPlaying.value?.item)
        // Apple can answer with another edition of a song, whose cover isn't known here.
        musicKit.onEvent(AppleMusicEvent.Song("9", "b (Live)", "Ana"))
        assertEquals(
            "b (Live)",
            playback.nowPlaying.value
                ?.item
                ?.title,
        )
        assertEquals(
            null,
            playback.nowPlaying.value
                ?.item
                ?.artwork,
        )
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.UNKNOWN, 5))
        playback.togglePause()
        assertEquals(listOf(listOf("1", "2"), listOf("1", "2")), musicKit.songs)
        assertEquals(songs[0], playback.nowPlaying.value?.item)
    }

    @Test
    fun anAlbumShowsItsCurrentSongUnderItsOwnCover() {
        playback.play(album.copy(artwork = "cover"))
        musicKit.onEvent(AppleMusicEvent.Song("7", "Track one", "Band"))
        val shown = playback.nowPlaying.value?.item
        assertEquals("Track one" to "cover", shown?.title to shown?.artwork)
    }

    @Test
    fun aDeviceMusicKitCannotRunOnIsExplained() {
        musicKit.starts = false
        playback.play(album)
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.UNSUPPORTED, null), phase)
    }

    @Test
    fun aConnectionMusicKitRetriesIsNotAFailureYet() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.NETWORK, 1, retrying = true))
        assertEquals(AppleMusicPhase.Starting, phase)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
    }

    @Test
    fun anErrorThatStopsPlaybackIsShownEvenIfMusicKitMeantToRetry() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Playing)
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.NETWORK, 1, retrying = true))
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.NETWORK, 1), phase)
    }

    @Test
    fun skippingATrackThatFailsKeepsTheAlbumPlaying() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Playing)
        val before = musicKit.pauses
        musicKit.onEvent(AppleMusicEvent.Failed(AppleMusicPlayProblem.NETWORK, 1, retrying = true))
        musicKit.onEvent(AppleMusicEvent.Loading)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
        // The skipped track's error doesn't turn a later pause into a failure.
        musicKit.onEvent(AppleMusicEvent.Paused)
        assertEquals(AppleMusicPhase.Paused, phase)
        assertEquals(before, musicKit.pauses)
    }

    @Test
    fun loadingIsNotPlaying() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Loading)
        assertEquals(AppleMusicPhase.Starting, phase)
    }

    @Test
    fun anItemPausedOrOvertakenWhileLoadingIsPausedWhenItStartsAnyway() {
        val interruptions = listOf(playback::togglePause, { audible.claim(AudibleSource.LIBRARY) })
        interruptions.forEach { interrupt ->
            playback.play(album)
            interrupt()
            val before = musicKit.pauses
            musicKit.onEvent(AppleMusicEvent.Playing)
            assertEquals(before + 1, musicKit.pauses)
            assertEquals(AppleMusicPhase.Paused, phase)
        }
    }

    @Test
    fun anItemStillLoadingAtSignOutStaysSilent() {
        playback.play(album)
        playback.stop()
        val before = musicKit.pauses
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(before + 1, musicKit.pauses)
        assertEquals(null, phase)
    }

    @Test
    fun musicKitMayResumeAfterAShortInterruption() {
        playback.play(album)
        musicKit.onEvent(AppleMusicEvent.Playing)
        musicKit.onEvent(AppleMusicEvent.Paused)
        musicKit.onEvent(AppleMusicEvent.Playing)
        assertEquals(AppleMusicPhase.Playing, phase)
    }

    @Test
    fun silenceEndsInAFailure() {
        val impatient = AppleMusicPlayback(musicKit, audible, scope, startLimitMillis = 50)
        impatient.play(album)
        assertEquals(AppleMusicPhase.Failed(AppleMusicPlayProblem.UNKNOWN, null), settled(impatient))
    }

    @Test
    fun aMissedPlayingEventIsNotAFailure() {
        val impatient = AppleMusicPlayback(musicKit, audible, scope, startLimitMillis = 50)
        impatient.play(album)
        musicKit.audible = true
        assertEquals(AppleMusicPhase.Playing, settled(impatient))
    }

    private fun settled(playback: AppleMusicPlayback) =
        runBlocking {
            withTimeout(WAIT_MILLIS) { playback.nowPlaying.first { it?.phase != AppleMusicPhase.Starting } }?.phase
        }

    private companion object {
        const val WAIT_MILLIS = 5_000L
    }
}
