package com.ensignenterprises.audio.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryPlacementRequest
import com.ensignenterprises.audio.platform.LocalNotice
import kotlinx.coroutines.launch

/** Moves songs, albums and stories between Music and Stories, for an admin. */
internal class LibraryMoves(
    private val library: LibraryApi,
) {
    /** Increases after a move, so shelves know to reload. */
    var changes by mutableIntStateOf(0)
        private set

    /** Returns the story or album that holds the item afterwards, or null if it did not move. */
    suspend fun move(
        kind: LibraryApi.KindMoveLibraryItem,
        id: String,
        to: LibraryKind,
    ): String? {
        val placed = loadLibrary { library.moveLibraryItem(kind.value, id, LibraryPlacementRequest(to)) }
        if (placed != null) changes++
        return placed?.itemId
    }
}

/** Asks first, because everyone who uses the server sees the change. */
@Composable
internal fun MoveButton(
    title: String,
    to: LibraryKind,
    move: suspend () -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    var asking by remember(title) { mutableStateOf(false) }
    var busy by remember(title) { mutableStateOf(false) }
    val label = if (to == LibraryKind.spoken) LibraryText.MOVE_TO_STORIES else LibraryText.MOVE_TO_MUSIC
    TextButton(onClick = { asking = true }, enabled = !busy) { Text(label) }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("$label?") },
        text = { Text(LibraryText.MOVE_CONFIRMATION.format(title)) },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                busy = true
                scope.launch {
                    if (!move()) notice(LibraryText.MOVE_FAILED)
                    busy = false
                }
            }) { Text("Move") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(LibraryText.CANCEL) } },
    )
}
