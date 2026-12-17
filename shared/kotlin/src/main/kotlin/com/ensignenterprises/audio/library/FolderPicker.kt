package com.ensignenterprises.audio.library

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ensignenterprises.audio.api.models.LibrarySong
import com.ensignenterprises.audio.platform.BackHandler

internal fun folderLabel(
    roots: List<String>,
    path: List<String>,
    spoken: Boolean,
): String {
    val kind = if (spoken) "Stories" else "Music"
    if (path.isEmpty()) return if (spoken) "All stories" else "All music"
    val root =
        when {
            path.first() !in roots -> "Folder unavailable"
            roots.size == 1 -> kind
            else -> "$kind ${roots.indexOf(path.first()) + 1}"
        }
    return (listOf(root) + path.drop(1)).joinToString(" / ")
}

@Composable
internal fun FolderPicker(
    songs: List<LibrarySong>,
    initial: List<String>,
    spoken: Boolean,
    dismiss: () -> Unit,
    select: (List<String>) -> Unit,
) {
    var path by remember { mutableStateOf(initial) }
    val roots = remember(songs) { songs.subfolders(emptyList()) }
    val children = remember(songs, path) { songs.subfolders(path) }
    val up = { path = path.dropLast(1) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(folderLabel(roots, path, spoken)) },
        text = {
            BackHandler(path.isNotEmpty(), up)
            LazyColumn {
                if (path.isNotEmpty()) item { TextButton(onClick = up) { Text("Up one level") } }
                items(children) { name ->
                    val label = if (path.isEmpty()) folderLabel(roots, listOf(name), spoken) else name
                    LibraryRow(label, null, "›", { path = path + name })
                }
                if (children.isEmpty()) item { Text("No subfolders") }
            }
        },
        confirmButton = {
            TextButton(onClick = { select(path) }) { Text(if (spoken) "Show parts" else "Show tracks") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
