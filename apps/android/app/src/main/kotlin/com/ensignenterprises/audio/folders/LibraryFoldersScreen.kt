package com.ensignenterprises.audio.folders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage

/** Admin settings for the folders the server indexes. */
@Composable
internal fun LibraryFoldersScreen(
    api: LibraryApi,
    folders: LibraryFolders,
) {
    var picking by rememberSaveable { mutableStateOf<LibraryKind?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val kind = picking
    if (kind != null) {
        FolderPicker(api, kind, pick = {
            picking = null
            folders.add(it, kind)
        }, cancel = { picking = null })
        return
    }
    when (folders.access) {
        FolderAccess.Loading -> LibraryLoading(Modifier.fillMaxWidth())
        FolderAccess.NotOwner, FolderAccess.Unavailable -> LibraryMessage(R.string.folders_unavailable, folders::retry)
        is FolderAccess.Owner ->
            LazyColumn {
                item { Text(stringResource(R.string.folders_explanation), Modifier.padding(horizontal = 20.dp)) }
                folderSections(folders, { picking = it }, { removing = it.id })
                item {
                    Column(Modifier.padding(20.dp)) {
                        OutlinedButton(onClick = folders::rescan, enabled = !folders.busy) {
                            Icon(Icons.Default.Refresh, null)
                            Text(stringResource(R.string.rescan_library), Modifier.padding(start = 8.dp))
                        }
                        OutlinedButton(onClick = folders::measureMusic, enabled = !folders.busy) {
                            Text(stringResource(R.string.measure_music))
                        }
                        Text(stringResource(R.string.measure_music_detail))
                        folders.latestScan?.let { scan ->
                            Text(stringResource(R.string.scan_info, scan.state.name, scan.discovered ?: 0))
                            scan.levelledTracks?.let { Text(stringResource(R.string.measured_count, it)) }
                        }
                    }
                }
            }
    }
    folders.roots.firstOrNull { it.id == removing }?.let { root: LibraryRoot ->
        RemoveFolderDialog(root, { folders.remove(root) }) { removing = null }
    }
}
