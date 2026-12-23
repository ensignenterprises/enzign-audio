package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryTrack
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.folders.folderRequest
import kotlinx.coroutines.launch
import retrofit2.HttpException
import java.net.HttpURLConnection.HTTP_NOT_FOUND

/**
 * Deletes imported files from the library inside this app. Only that library
 * offers it; a server refuses (ADR 0020). It keeps going when the listener
 * leaves the screen. [deleted] runs after every attempt that removed
 * something, with whether the whole collection is gone.
 */
internal class DeviceDeletes(
    private val connection: DeviceConnection,
    private val deleted: (Boolean) -> Unit,
) {
    /** Shows a delete button on each row in place of the usual ones. */
    var editing by mutableStateOf(false)
    var asking by mutableStateOf<List<LibraryTrack>>(emptyList())
    var failed by mutableStateOf(false)
        private set
    private var busy = false

    fun delete(
        tracks: List<LibraryTrack>,
        total: Int,
    ) {
        if (busy) return
        busy = true
        connection.scope.launch {
            var gone = 0
            for (track in tracks) {
                val error = folderRequest { connection.library.deleteLibraryTrack(track.id) }.exceptionOrNull()
                if (error == null || (error as? HttpException)?.code() == HTTP_NOT_FOUND) gone++
            }
            busy = false
            failed = gone < tracks.size
            if (gone > 0) {
                connection.uploadQueue.libraryChanged()
                deleted(gone == total)
            }
        }
    }
}

/** Deletes for the library inside this app, or null for a server's. */
@Composable
internal fun rememberDeletes(
    connection: DeviceConnection,
    gone: () -> Unit,
    changed: () -> Unit,
): DeviceDeletes? =
    remember(connection) {
        DeviceDeletes(connection) { all -> if (all) gone() else changed() }.takeIf { connection.onDevice }
    }

@Composable
internal fun DeleteActions(
    deletes: DeviceDeletes,
    tracks: List<LibraryTrack>,
) {
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextButton(onClick = { deletes.editing = !deletes.editing }) {
            Text(if (deletes.editing) LibraryText.DONE else LibraryText.DELETE_FROM_DEVICE)
        }
        if (deletes.editing) {
            TextButton(onClick = { deletes.asking = tracks }) { Text(LibraryText.DELETE_ALL) }
        }
    }
    if (deletes.failed) Text(LibraryText.DELETE_FAILED, Modifier.padding(horizontal = 20.dp))
    val asking = deletes.asking
    if (asking.isEmpty()) return
    AlertDialog(
        onDismissRequest = { deletes.asking = emptyList() },
        title = { Text(asking.singleOrNull()?.title ?: "${asking.size} files") },
        text = { Text(LibraryText.DELETE_CONFIRMATION) },
        confirmButton = {
            TextButton(onClick = {
                deletes.asking = emptyList()
                deletes.delete(asking, tracks.size)
            }) { Text(LibraryText.DELETE) }
        },
        dismissButton = {
            TextButton(onClick = { deletes.asking = emptyList() }) { Text(LibraryText.CANCEL) }
        },
    )
}

@Composable
internal fun DeleteTrackButton(
    deletes: DeviceDeletes,
    track: LibraryTrack,
) {
    IconButton(onClick = { deletes.asking = listOf(track) }) {
        Icon(Icons.Default.Delete, "Delete ${track.title}")
    }
}
