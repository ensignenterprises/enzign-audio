package com.ensignenterprises.audio.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.LibraryRow

/** Everything kept on this device, which opens and plays without a connection. */
@Composable
internal fun DownloadsScreen(
    downloads: Downloads,
    open: (SavedCollection) -> Unit,
) {
    val state by downloads.state.collectAsState()
    var removing by remember { mutableStateOf<SavedCollection?>(null) }
    val library = state.library
    LazyColumn(Modifier.fillMaxSize()) {
        item { DownloadsSummary(state) }
        if (downloads.asksAboutMobileData) {
            item { MobileDataSetting(library.mobileData, downloads::useMobileData) }
        }
        items(library.collections, key = { it.key }) { collection ->
            val progress = library.progress(collection.key)
            LibraryRow(
                collection.title,
                listOfNotNull(collection.artist, progress?.label()).joinToString(" · "),
                fileSize(progress?.bytes ?: 0),
                { open(collection) },
            ) {
                IconButton(onClick = { removing = collection }) {
                    Icon(Icons.Default.Delete, "Remove ${collection.title}")
                }
            }
        }
    }
    removing?.let { collection ->
        val unfinished = library.progress(collection.key)?.finished == false
        RemoveDownload(unfinished, { removing = null }) { downloads.remove(collection.key) }
    }
}

@Composable
private fun DownloadsSummary(state: DownloadsState) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        val library = state.library
        val text =
            if (library.collections.isEmpty()) {
                "Open an album, story or playlist and choose Download to keep it on this device."
            } else {
                fileSize(library.bytes) + " on this device. Plays without a connection."
            }
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val current = state.current?.let { library.tracks[it] }
        val hold = state.hold
        when {
            hold != null -> Text(hold.message(), Modifier.padding(top = 8.dp))
            current != null ->
                Text(
                    "Downloading ${current.title}, ${fileSize(state.received)}. Keep the app open or play something.",
                    Modifier.padding(top = 8.dp),
                )
        }
    }
}

@Composable
private fun MobileDataSetting(
    allowed: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = allowed, role = Role.Switch, onValueChange = change)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Download on mobile data", Modifier.weight(1f))
        Switch(checked = allowed, onCheckedChange = null)
    }
}
