package com.ensignenterprises.audio.downloads

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.ArchiveIcons
import com.ensignenterprises.audio.platform.LocalNotice
import kotlinx.coroutines.launch

private const val COULD_NOT_START = "Couldn’t start the download. Check your connection and free space."

/** Keeps a collection on this device, shows how far that is, and removes it again. */
@Composable
internal fun DownloadButton(
    downloads: Downloads,
    kind: SavedKind,
    id: String,
) {
    val state by downloads.state.collectAsState()
    val scope = rememberCoroutineScope()
    val notice = LocalNotice.current
    var asking by remember(id) { mutableStateOf(false) }
    var removing by remember(id) { mutableStateOf(false) }
    val key = kind.name.lowercase() + "/" + id
    val progress = state.library.progress(key)
    // Lines its text up with the buttons above it.
    val edge = Modifier.padding(horizontal = 8.dp)
    if (progress == null) {
        TextButton(
            enabled = !asking,
            modifier = edge,
            onClick = {
                asking = true
                scope.launch {
                    if (!downloads.add(kind, id)) notice(COULD_NOT_START)
                    asking = false
                }
            },
        ) { DownloadLabel("Download") }
    } else {
        TextButton(onClick = { removing = true }, modifier = edge) { DownloadLabel(progress.label()) }
    }
    if (removing) {
        RemoveDownload(progress?.finished == false, { removing = false }) { downloads.remove(key) }
    }
}

@Composable
private fun DownloadLabel(text: String) {
    Icon(ArchiveIcons.download, null)
    Text(text, Modifier.padding(start = 8.dp))
}

@Composable
internal fun RemoveDownload(
    unfinished: Boolean,
    close: () -> Unit,
    remove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (unfinished) "Stop this download?" else "Remove this download?") },
        text = { Text("Its files are deleted from this device. Everything stays on your server.") },
        confirmButton = {
            TextButton(onClick = {
                close()
                remove()
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Keep") } },
    )
}
