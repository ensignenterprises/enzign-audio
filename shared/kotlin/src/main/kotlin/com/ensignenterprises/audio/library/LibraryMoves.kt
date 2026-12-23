package com.ensignenterprises.audio.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryPlacementRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Moves songs, albums and stories between Music and Stories, for an admin.
 * The scope outlives the player and the page a move was started from.
 */
internal class LibraryMoves(
    private val library: LibraryApi,
    private val scope: CoroutineScope,
) {
    /** Increases after a move, so shelves know to reload. */
    var changes by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set

    /** Calls [moved] with the story or album that holds the item afterwards, or else [failed]. */
    fun move(
        kind: LibraryApi.KindMoveLibraryItem,
        id: String,
        to: LibraryKind,
        failed: () -> Unit,
        moved: suspend (String) -> Unit,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val placed = loadLibrary { library.moveLibraryItem(kind.value, id, LibraryPlacementRequest(to)) }
                if (placed == null) {
                    failed()
                } else {
                    changes++
                    moved(placed.itemId)
                }
            } finally {
                busy = false
            }
        }
    }
}

/** Asks first, because everyone who uses the server sees the change. */
@Composable
internal fun MoveButton(
    title: String,
    to: LibraryKind,
    enabled: Boolean,
    move: () -> Unit,
) {
    var asking by remember(title) { mutableStateOf(false) }
    val label = if (to == LibraryKind.spoken) LibraryText.MOVE_TO_STORIES else LibraryText.MOVE_TO_MUSIC
    TextButton(onClick = { asking = true }, enabled = enabled) { Text(label) }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("$label?") },
        text = { Text(LibraryText.MOVE_CONFIRMATION.format(title)) },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                move()
            }) { Text("Move") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(LibraryText.CANCEL) } },
    )
}
