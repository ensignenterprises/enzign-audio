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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.LibraryRoot
import com.ensignenterprises.audio.library.LibraryText

/** Music and audiobook folder lists, each with an add button. */
internal fun LazyListScope.folderSections(
    folders: LibraryFolders,
    add: (LibraryKind) -> Unit,
    remove: (LibraryRoot) -> Unit,
) {
    for (kind in listOf(LibraryKind.music, LibraryKind.spoken)) {
        item(key = "title-$kind") {
            Text(
                if (kind == LibraryKind.music) LibraryText.MUSIC_FOLDERS else LibraryText.SPOKEN_FOLDERS,
                Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp),
                fontFamily = FontFamily.Serif,
                fontSize = 22.sp,
            )
        }
        val roots = folders.roots.ofKind(kind)
        if (roots.isEmpty()) {
            item(key = "empty-$kind") {
                Text(
                    LibraryText.NO_FOLDERS,
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (root in roots) item(key = root.id) { FolderRow(root, { remove(root) }, enabled = !folders.busy) }
        item(key = "add-$kind") {
            TextButton(onClick = { add(kind) }, enabled = !folders.busy, modifier = Modifier.padding(start = 8.dp)) {
                Icon(Icons.Default.Add, null)
                Text(LibraryText.ADD_FOLDER, Modifier.padding(start = 8.dp))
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
                    if (root.managed) LibraryText.FOLDER_MANAGED else null,
                    if (root.available) null else LibraryText.FOLDER_UNAVAILABLE,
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
                Icon(Icons.Default.Delete, LibraryText.REMOVE_FOLDER)
            }
        }
    }
}

@Composable
private fun FolderNoticeText(notice: FolderNotice) {
    val text =
        when (notice) {
            FolderNotice.ScanStarted -> LibraryText.SCAN_STARTED
            FolderNotice.FullUnavailable -> LibraryText.FULL_SCAN_UNAVAILABLE
            FolderNotice.SavedScanNotStarted -> LibraryText.FOLDER_SAVED_SCAN_FAILED
            FolderNotice.Failed -> LibraryText.FOLDER_CHANGE_FAILED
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
        title = { Text(LibraryText.REMOVE_FOLDER) },
        text = { Text(LibraryText.REMOVE_FOLDER_CONFIRMATION.format(root.path)) },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                confirm()
            }) { Text(LibraryText.REMOVE_FOLDER) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(LibraryText.CANCEL) } },
    )
}
