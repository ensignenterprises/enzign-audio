package com.ensignenterprises.audio.folders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind
import com.ensignenterprises.audio.api.models.ServerFolderList
import com.ensignenterprises.audio.library.LibraryLoading
import com.ensignenterprises.audio.library.LibraryMessage
import com.ensignenterprises.audio.library.LibraryRow

/**
 * Browses folders on the server, not on this phone, starting from the
 * server's home and drive folders. Only folder names are shown.
 */
@Composable
internal fun FolderPicker(
    api: LibraryApi,
    kind: LibraryKind,
    pick: (String) -> Unit,
    cancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The trail of folders opened from the starting places. Up steps back
    // along it, so it works while a listing is loading or has failed.
    var trail by rememberSaveable(stateSaver = trailSaver) { mutableStateOf(FolderTrail()) }
    val path = trail.current
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    var listing by remember(path, attempt) { mutableStateOf<Result<ServerFolderList>?>(null) }
    LaunchedEffect(path, attempt) {
        listing = folderRequest { api.browseServerFolders(path) }
    }
    val current = listing?.getOrNull()
    val up = { trail = trail.up() }
    BackHandler { if (path == null) cancel() else up() }
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (path == null) cancel() else up() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        if (kind == LibraryKind.music) R.string.choose_music_folder else R.string.choose_spoken_folder,
                    ),
                    fontFamily = FontFamily.Serif,
                    fontSize = 22.sp,
                )
                Text(
                    path ?: stringResource(R.string.server_places),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.StartEllipsis,
                )
            }
        }
        Box(Modifier.weight(1f)) {
            when {
                listing == null -> LibraryLoading(Modifier.fillMaxWidth())
                current == null ->
                    Column {
                        listing?.exceptionOrNull()?.let(::problemDetail)?.let { Text(it, Modifier.padding(20.dp)) }
                        LibraryMessage(R.string.folders_unavailable, { attempt++ })
                    }
                else -> FolderList(current) { trail = trail.open(it) }
            }
        }
        val chosen = current?.path
        if (chosen != null) {
            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) }
                Button(onClick = { pick(chosen) }, Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(stringResource(R.string.use_this_folder))
                }
            }
        }
    }
}

@Composable
private fun FolderList(
    listing: ServerFolderList,
    open: (String) -> Unit,
) {
    LazyColumn {
        if (listing.folders.isEmpty()) {
            item { Text(stringResource(R.string.no_subfolders), Modifier.padding(20.dp)) }
        }
        // Names are unique within a folder; a link and its target share a path.
        items(listing.folders, key = { it.name }) { folder ->
            LibraryRow(folder.name, if (listing.path == null) folder.path else null, "›", { open(folder.path) })
        }
        if (listing.truncated) {
            item { Text(stringResource(R.string.folders_truncated), Modifier.padding(20.dp)) }
        }
    }
}
