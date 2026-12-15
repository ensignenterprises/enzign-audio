package com.ensignenterprises.audio.uploads

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.UploadFolder
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage

/** Pick music, audiobooks or books on the phone and send them to a library folder. */
@Composable
internal fun UploadScreen(uploads: Uploads) {
    val resolver = LocalContext.current.contentResolver
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val policy = (uploads.access as? UploadAccess.Ready)?.policy
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            policy?.folders?.firstOrNull { it.rootId == target }?.let { folder ->
                uploads.add(uris.mapNotNull { PickedFile.of(resolver, it) }, folder)
            }
        }
    when {
        uploads.access == UploadAccess.Loading -> LibraryLoading(Modifier.fillMaxWidth())
        policy == null || !policy.allowed -> LibraryMessage(R.string.uploads_unavailable, uploads::retry)
        else ->
            LazyColumn {
                item { Text(stringResource(R.string.uploads_explanation), Modifier.padding(horizontal = 20.dp)) }
                if (policy.folders.isEmpty()) {
                    item { Text(stringResource(R.string.no_folders), Modifier.padding(20.dp)) }
                }
                items(policy.folders, key = { it.rootId }) { folder ->
                    UploadFolderRow(folder) {
                        target = folder.rootId
                        pick.launch(pickerTypes(folder.kind))
                    }
                }
                items(uploads.items) { UploadRow(it) }
                if (uploads.items.any { it.state !is UploadState.Waiting && it.state !is UploadState.Sending }) {
                    item {
                        TextButton(onClick = uploads::clearFinished, Modifier.padding(start = 8.dp)) {
                            Text(stringResource(R.string.uploads_clear))
                        }
                    }
                }
            }
    }
}

@Composable
private fun UploadFolderRow(
    folder: UploadFolder,
    choose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val kind = if (folder.kind == LibraryKind.music) R.string.uploads_music else R.string.uploads_spoken
            Text(
                stringResource(kind),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = choose) {
            Icon(Icons.Default.Add, null)
            Text(stringResource(R.string.uploads_choose), Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun UploadRow(item: UploadItem) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (item.state) {
                is UploadState.Done -> Icon(Icons.Default.CheckCircle, stringResource(R.string.uploads_done))
                is UploadState.Failed, UploadState.Refused ->
                    Icon(Icons.Default.Warning, stringResource(R.string.uploads_failed))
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
                        stringResource(R.string.uploads_book_stored),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            UploadState.Refused ->
                Text(stringResource(R.string.uploads_refused), color = MaterialTheme.colorScheme.error)
            is UploadState.Failed ->
                Text(state.detail ?: stringResource(R.string.uploads_failed), color = MaterialTheme.colorScheme.error)
        }
    }
}
