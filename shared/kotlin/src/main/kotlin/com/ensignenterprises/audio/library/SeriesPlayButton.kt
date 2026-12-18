package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryBookDetail
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.storyFolderQueue
import com.ensignenterprises.audio.progress.latestPosition
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private const val PARALLEL_BOOKS = 4

@Composable
internal fun SeriesPlayButton(
    entries: List<ShelfEntry>,
    connection: DeviceConnection,
    listening: Listening,
    player: PlaybackEngine?,
) {
    if (player == null) return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Button(
        enabled = !busy,
        modifier = Modifier.padding(horizontal = 20.dp),
        onClick = {
            busy = true
            scope.launch {
                try {
                    failed = !playSeries(entries, connection, listening, player)
                } finally {
                    busy = false
                }
            }
        },
    ) {
        Text(
            when {
                busy -> "Preparing series…"
                failed -> "Couldn’t load series. Try again"
                else -> "Play series"
            },
        )
    }
}

private suspend fun playSeries(
    entries: List<ShelfEntry>,
    connection: DeviceConnection,
    listening: Listening,
    player: PlaybackEngine,
): Boolean {
    val ids = entries.map { it.id }.distinct()
    val remote = loadStoryProgress(connection.progress, ids) ?: return false
    val local = listening.history.positions(ids)
    val saved = ids.mapNotNull { latestPosition(local[it], remote[it]) }.associateBy { it.bookId }
    val order = seriesPlaybackOrder(ids, saved)
    val stories = loadSeries(connection, order)
    currentCoroutineContext().ensureActive()
    return if (stories.isNullOrEmpty() || stories.any { it.parts.isEmpty() }) {
        false
    } else {
        player.loadQueue(storyFolderQueue(stories, 0, saved))
        listening.server.listened(stories.first().book.entry())
        true
    }
}

private suspend fun loadSeries(
    connection: DeviceConnection,
    order: List<String>,
): List<LibraryBookDetail>? {
    val stories = mutableListOf<LibraryBookDetail>()
    for (batch in order.chunked(PARALLEL_BOOKS)) {
        val details =
            loadLibrary {
                coroutineScope { batch.map { async { connection.library.getLibraryBook(it) } }.awaitAll() }
            } ?: return null
        stories.addAll(details)
    }
    return stories
}
