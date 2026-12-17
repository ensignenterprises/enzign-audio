package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryStoryFolderDetail
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.playStoryFolder
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.latestPosition
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Suppress("LongParameterList")
@Composable
internal fun StoryFolderDetail(
    connection: DeviceConnection,
    rootId: String,
    path: String,
    player: PlaybackEngine?,
    listening: Listening,
) {
    var folder by remember(connection, rootId, path) { mutableStateOf<LibraryStoryFolderDetail?>(null) }
    var remote by remember(connection, rootId, path) { mutableStateOf<Map<String, Progress>?>(null) }
    var loading by remember(connection, rootId, path) { mutableStateOf(true) }
    var attempt by remember(connection, rootId, path) { mutableIntStateOf(0) }
    LaunchedEffect(connection, rootId, path, attempt) {
        loading = true
        val detail = loadLibrary { connection.library.getLibraryStoryFolder(rootId, path) }
        folder = detail
        remote = detail?.let { loadStoryProgress(connection.progress, it.stories.map { story -> story.book.id }) }
        loading = false
    }
    val stories = folder?.stories
    val positionsById = remote
    if (loading) {
        LibraryLoading(Modifier.fillMaxWidth())
        return
    }
    if (stories == null || positionsById == null) {
        LibraryMessage("Couldn’t load the story folder.", { attempt++ })
        return
    }
    val activity = remember(player) { player?.progress?.map { it.item to it.showPlay }?.distinctUntilChanged() }
    val playback = activity?.collectAsState(initial = null)?.value
    val positions =
        remember(stories, positionsById, listening, playback) {
            stories.map { story ->
                latestPosition(listening.history.position(story.book.id), positionsById[story.book.id])
            }
        }
    val scope = rememberCoroutineScope()
    StoryFolderParts(stories, positions, player != null) { index ->
        if (player != null) {
            val book = stories[index].book
            val latest = latestPosition(listening.history.position(book.id), positionsById[book.id])
            player.playStoryFolder(stories, index, latest?.takeUnless { it.finished })
            scope.launch { listening.server.listened(book.entry()) }
        }
    }
}

@Composable
private fun StoryFolderParts(
    stories: List<LibraryBookDetail>,
    positions: List<BookPosition?>,
    playbackAvailable: Boolean,
    play: (Int) -> Unit,
) {
    LazyColumn {
        nextStoryIndex(positions)?.let { index ->
            item {
                Button(
                    onClick = { play(index) },
                    enabled = playbackAvailable,
                    modifier = Modifier.padding(20.dp),
                ) { Text("Continue: ${stories[index].book.title}") }
            }
        }
        itemsIndexed(stories, key = { _, story -> story.book.id }) { index, story ->
            val status =
                when (positions[index]?.finished) {
                    true -> "Finished"
                    false -> "In progress"
                    null -> "Not started"
                }
            LibraryRow(
                story.book.title,
                story.book.author ?: story.book.artist,
                status,
                { play(index) },
                enabled = playbackAvailable,
            )
        }
    }
}

private suspend fun loadStoryProgress(
    api: ProgressApi,
    ids: List<String>,
): Map<String, Progress>? {
    val positions = mutableMapOf<String, Progress>()
    for (batch in ids.chunked(PROGRESS_BATCH_SIZE)) {
        val list = loadLibrary { api.listProgress(ProgressApi.StateListProgress.all, batch.size, batch) } ?: return null
        list.items.associateByTo(positions, Progress::id)
    }
    return positions
}

private const val PROGRESS_BATCH_SIZE = 100
