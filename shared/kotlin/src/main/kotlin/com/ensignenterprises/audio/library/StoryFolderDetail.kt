package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.api.models.LibraryStoryFolderDetail
import com.ensignenterprises.audio.api.models.Progress
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.storyFolderQueue
import com.ensignenterprises.audio.progress.BookPosition
import com.ensignenterprises.audio.progress.latestPosition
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
    val ids = remember(stories) { stories.map { it.book.id } }
    val history = listening.history
    val saved by remember(history, ids) { history.observePositions(ids) }
        .collectAsState(initial = remember(history, ids) { history.positions(ids) })
    val positions = remember(ids, positionsById, saved) { ids.map { latestPosition(saved[it], positionsById[it]) } }
    var query by rememberSaveable(connection.libraryKey, rootId, path) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    StoryFolderParts(stories, positions, query, { query = it }, player != null) { index ->
        if (player != null) {
            val local = history.positions(ids)
            val latest = ids.mapNotNull { id -> latestPosition(local[id], positionsById[id]) }.associateBy { it.bookId }
            player.loadQueue(storyFolderQueue(stories, index, latest))
            scope.launch { listening.server.listened(stories[index].book.entry()) }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun StoryFolderParts(
    stories: List<LibraryBookDetail>,
    positions: List<BookPosition?>,
    query: String,
    updateQuery: (String) -> Unit,
    playbackAvailable: Boolean,
    play: (Int) -> Unit,
) {
    val visible = remember(stories, query) { stories.matchingStories(query) }
    LazyColumn {
        item { DetailSearch(query, updateQuery, "Search stories and chapters") }
        nextStoryIndex(positions)?.let { index ->
            item {
                Button(
                    onClick = { play(index) },
                    enabled = playbackAvailable,
                    modifier = Modifier.padding(20.dp),
                ) { Text("Continue: ${stories[index].book.title}") }
            }
        }
        if (visible.isEmpty()) {
            item { Text("No matching stories", Modifier.padding(20.dp)) }
        }
        items(visible, key = { it.value.book.id }) { (index, story) ->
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

internal suspend fun loadStoryProgress(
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
