package com.ensignenterprises.audio.folders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot

/** Music and audiobook folder lists, each with an add button. */
internal fun LazyListScope.folderSections(
    folders: LibraryFolders,
    add: (LibraryKind) -> Unit,
    remove: (LibraryRoot) -> Unit,
) {
    for (kind in listOf(LibraryKind.music, LibraryKind.spoken)) {
        item(key = "title-$kind") {
            Text(
                stringResource(if (kind == LibraryKind.music) R.string.music_folders else R.string.spoken_folders),
                Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp),
                fontFamily = FontFamily.Serif,
                fontSize = 22.sp,
            )
        }
        val roots = folders.roots.ofKind(kind)
        if (roots.isEmpty()) {
            item(key = "empty-$kind") {
                Text(
                    stringResource(R.string.no_folders),
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (root in roots) item(key = root.id) { FolderRow(root, { remove(root) }, enabled = !folders.busy) }
        item(key = "add-$kind") {
            TextButton(onClick = { add(kind) }, enabled = !folders.busy, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.Default.Add, null)
                Text(stringResource(R.string.add_folder), Modifier.padding(start = 8.dp))
            }
        }
    }
    item(key = "notice") { folders.notice?.let { FolderNoticeText(it) } }
}

@Composable
private fun FolderRow(
    root: LibraryRoot,
    remove: () -> Unit,
    enabled: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(root.path, maxLines = 2, overflow = TextOverflow.StartEllipsis)
            val status =
                listOfNotNull(
                    if (root.managed) stringResource(R.string.folder_managed) else null,
                    if (root.available) null else stringResource(R.string.folder_unavailable),
                )
            if (status.isNotEmpty()) {
                Text(
                    status.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.run { if (root.available) onSurfaceVariant else error },
                )
            }
        }
        if (!root.managed) {
            IconButton(onClick = remove, enabled = enabled) {
                Icon(Icons.Default.Delete, stringResource(R.string.remove_folder))
            }
        }
    }
}

@Composable
private fun FolderNoticeText(notice: FolderNotice) {
    val text =
        when (notice) {
            FolderNotice.ScanStarted -> stringResource(R.string.scan_started)
            FolderNotice.FullUnavailable -> stringResource(R.string.full_scan_unavailable)
            FolderNotice.SavedScanNotStarted -> stringResource(R.string.folder_saved_scan_failed)
            FolderNotice.Failed -> stringResource(R.string.folder_change_failed)
            is FolderNotice.Server -> notice.detail
        }
    Text(text, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RemoveFolderDialog(
    root: LibraryRoot,
    confirm: () -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.remove_folder)) },
        text = { Text(stringResource(R.string.remove_folder_confirmation, root.path)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                confirm()
            }) { Text(stringResource(R.string.remove_folder)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
