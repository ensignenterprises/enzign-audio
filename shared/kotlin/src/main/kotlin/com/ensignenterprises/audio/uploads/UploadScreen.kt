package com.ensignenterprises.audio.uploads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage

private const val SERVER_ADD_HINT = "Choose a library folder for your music or audiobooks."
private const val ON_DEVICE_ADD_HINT =
    "Choose files on this device. The app keeps its own copies, so they take up space, " +
        "and deleting the app deletes them. Your originals stay where they are."

@Composable
internal fun UploadScreen(
    uploads: Uploads,
    picker: AudioPicker,
) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var unreadable by rememberSaveable { mutableStateOf(false) }
    val policy = (uploads.access as? UploadAccess.Ready)?.policy
    val pick =
        picker.rememberPick { files ->
            unreadable = files.isEmpty()
            policy?.folders?.firstOrNull { it.rootId == target }?.let { uploads.add(files, it) }
        }
    when {
        uploads.access == UploadAccess.Loading -> LibraryLoading(Modifier.fillMaxWidth())
        policy == null || !policy.allowed -> LibraryMessage("Audio uploads are unavailable.", uploads::retry)
        else ->
            LazyColumn {
                item {
                    val hint = if (uploads.onDevice) ON_DEVICE_ADD_HINT else SERVER_ADD_HINT
                    Text(hint, Modifier.padding(horizontal = 20.dp))
                }
                if (policy.folders.isEmpty()) {
                    item { Text("No library folders are configured.", Modifier.padding(20.dp)) }
                }
                items(policy.folders, key = { it.rootId }) { folder ->
                    UploadFolderRow(folder, uploads.onDevice) {
                        target = folder.rootId
                        pick()
                    }
                }
                if (unreadable) {
                    item { Text("The selected files could not be read.", Modifier.padding(20.dp)) }
                }
                items(uploads.items) { UploadRow(it, uploads.onDevice) }
                if (uploads.items.any { it.state !is UploadState.Waiting && it.state !is UploadState.Sending }) {
                    item {
                        TextButton(onClick = uploads::clearFinished, Modifier.padding(start = 8.dp)) {
                            Text("Clear finished")
                        }
                    }
                }
            }
    }
}

@Composable
private fun UploadFolderRow(
    folder: UploadFolder,
    onDevice: Boolean,
    choose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val music = folder.kind == LibraryKind.music
            Text(
                when {
                    onDevice && music -> "MP3, M4A, FLAC and more"
                    onDevice -> "Files chosen together become one book"
                    music -> "Music"
                    else -> "Audiobooks"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = choose) {
            Icon(Icons.Default.Add, null)
            Text("Choose files", Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun UploadRow(
    item: UploadItem,
    onDevice: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (item.state) {
                is UploadState.Done -> Icon(Icons.Default.CheckCircle, if (onDevice) "Added" else "Uploaded")
                is UploadState.Failed, UploadState.Refused ->
                    Icon(Icons.Default.Warning, if (onDevice) "Not added" else "Upload failed")
                else -> Unit
            }
            Text(item.source.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (val state = item.state) {
            UploadState.Waiting -> LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
            is UploadState.Sending ->
                LinearProgressIndicator(
                    progress = { (state.sent.toFloat() / item.source.size.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            is UploadState.Done ->
                if (!state.indexed) {
                    Text(
                        "Uploaded. The file will appear after a library scan.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            UploadState.Refused ->
                Text("Unsupported file type or size.", color = MaterialTheme.colorScheme.error)
            is UploadState.Failed ->
                Text(
                    state.detail ?: if (onDevice) "Couldn’t add this file" else "Upload failed",
                    color = MaterialTheme.colorScheme.error,
                )
        }
    }
}
