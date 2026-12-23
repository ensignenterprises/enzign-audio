package com.ensignenterprises.audio.playback

import androidx.compose.runtime.Composable
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.connection.PairedOrigin
import com.ensignenterprises.audio.library.LibraryMoves
import com.ensignenterprises.audio.library.MoveButton
import com.ensignenterprises.audio.library.loadLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Moves the song being played to Stories and goes on with it there. */
@Composable
internal fun MoveToStories(
    moves: LibraryMoves,
    connection: DeviceConnection,
    player: PlaybackEngine,
    progress: PlaybackProgress,
) {
    val item = progress.item ?: return
    MoveButton(item.title, LibraryKind.spoken) {
        val story = moves.move(LibraryApi.KindMoveLibraryItem.track, item.id, LibraryKind.spoken)
        // It has moved even if the story can't be opened right now.
        if (story != null) player.continueAsStory(item.id, story, connection.library)
        story != null
    }
}

/** Plays a song's new story from where the song is, unless another song is on by now. */
internal suspend fun PlaybackEngine.continueAsStory(
    track: String,
    story: String,
    library: LibraryApi,
) {
    val detail = loadLibrary { library.getLibraryBook(story) } ?: return
    val part = detail.parts.indexOfFirst { it.id == track }
    val now = currentProgress()
    if (part < 0 || now.item?.id != track) return
    // "Resume music" should not go back to it.
    if (now.timeline.items.size > 1 && PlaybackCommand.EDIT_QUEUE in now.commands) removeMediaItem(now.itemIndex)
    playBook(detail, part, PairedOrigin, now.positionMs)
    if (now.showPlay) {
        val started = withTimeoutOrNull(START_MS) { progress.first { it.item?.bookId == story && !it.showPlay } }
        if (started != null) togglePlayback()
    }
}

private const val START_MS = 3000L
