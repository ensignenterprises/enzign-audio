package com.ensignenterprises.audio.uploads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage

private const val SERVER_ADD_HINT = "Choose files, or a whole folder with everything in it."
private const val ON_DEVICE_ADD_HINT =
    "Choose files on this device, or a whole folder with everything in it. The app keeps its own copies, " +
        "so they take up space, and deleting the app deletes them. Your originals stay where they are."

/** Longer queues list only what is left or failed. */
private const val MAX_LISTED_DONE = 50

@Composable
internal fun UploadScreen(
    uploads: Uploads,
    picker: AudioPicker,
) {
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    val policy = (uploads.access as? UploadAccess.Ready)?.policy
    val add = { pick: AudioPick, nothing: String ->
        reading = false
        val folder = policy?.folders?.firstOrNull { it.rootId == target }
        notice = nothing.takeIf { folder != null && !uploads.add(pick, folder) }
    }
    val files = picker.rememberPick { add(it, "The selected files could not be read.") }
    val wholeFolder =
        picker.rememberPickFolder({ reading = true }) {
            add(it, "There is no music in that folder that can be added.")
        }
    when {
        uploads.access == UploadAccess.Loading -> LibraryLoading(Modifier.fillMaxWidth())
        policy == null || !policy.allowed -> LibraryMessage("Audio uploads are unavailable.", uploads::retry)
        else -> {
            val listed = listed(uploads)
            LazyColumn {
                item {
                    val hint = if (uploads.onDevice) ON_DEVICE_ADD_HINT else SERVER_ADD_HINT
                    Text(hint, Modifier.padding(horizontal = 20.dp))
                }
                if (policy.folders.isEmpty()) {
                    item { Text("No library folders are configured.", Modifier.padding(20.dp)) }
                }
                items(policy.folders, key = { it.rootId }) { folder ->
                    UploadFolderRow(
                        folder,
                        uploads.onDevice,
                        !reading,
                        chooseFiles = {
                            target = folder.rootId
                            files()
                        },
                        chooseFolder = {
                            target = folder.rootId
                            wholeFolder()
                        },
                    )
                }
                if (reading) item { ReadingFolder() }
                notice?.let { item { Text(it, Modifier.padding(20.dp)) } }
                item { UploadProgress(uploads) }
                items(listed) { UploadRow(it, uploads.onDevice) }
                if (uploads.onDevice && uploads.counts.total == 0) {
                    item { ImportSteps(picker.steps, Modifier.padding(20.dp)) }
                }
            }
        }
    }
}

@Composable
private fun listed(uploads: Uploads): List<UploadItem> =
    // The states behind the filter change as often as the counts do.
    remember(uploads.counts) {
        val items = uploads.items.toList()
        if (items.size <= MAX_LISTED_DONE) items else items.filter { it.state !is UploadState.Done }
    }

@Composable
private fun ReadingFolder() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text("Looking through the folder…")
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UploadFolderRow(
    folder: UploadFolder,
    onDevice: Boolean,
    enabled: Boolean,
    chooseFiles: () -> Unit,
    chooseFolder: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        val music = folder.kind == LibraryKind.music
        Text(
            when {
                onDevice && music -> "MP3, M4A, FLAC and more"
                music -> "Music"
                onDevice -> "Files chosen together become one book. In a folder, each folder inside is a book."
                else -> "Audiobooks. Files chosen together become one book. In a folder, each folder inside is a book."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = chooseFiles, enabled = enabled) {
                Icon(Icons.Default.Add, null)
                Text("Choose files", Modifier.padding(start = 8.dp))
            }
            OutlinedButton(onClick = chooseFolder, enabled = enabled) {
                Icon(Icons.Default.Add, null)
                Text("Choose a folder", Modifier.padding(start = 8.dp))
            }
        }
    }
}
