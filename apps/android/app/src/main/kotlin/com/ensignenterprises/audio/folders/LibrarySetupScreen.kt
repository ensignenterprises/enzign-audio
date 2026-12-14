package com.ensignenterprises.audio.folders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.R
import com.ensignenterprises.audio.api.apis.LibraryApi
import com.ensignenterprises.audio.api.models.LibraryKind

/**
 * First-run setup for an admin whose server has no library folders yet.
 * Both kinds are optional, and the whole step can be skipped.
 */
@Composable
internal fun LibrarySetupScreen(
    api: LibraryApi,
    folders: LibraryFolders,
    finish: () -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf<LibraryKind?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    val kind = picking
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (kind != null) {
            FolderPicker(api, kind, pick = {
                picking = null
                folders.add(it, kind)
            }, cancel = { picking = null })
            return@Column
        }
        LazyColumn(Modifier.weight(1f)) {
            item {
                Text(
                    stringResource(R.string.setup_title),
                    Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp),
                    fontFamily = FontFamily.Serif,
                    fontSize = 32.sp,
                )
            }
            item {
                Text(stringResource(R.string.setup_explanation), Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
            }
            folderSections(folders, { picking = it }, { removing = it.id })
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = finish) { Text(stringResource(R.string.setup_skip)) }
            Button(
                onClick = finish,
                enabled = folders.roots.isNotEmpty(),
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            ) {
                Text(stringResource(R.string.setup_done))
            }
        }
    }
    folders.roots.firstOrNull { it.id == removing }?.let { root ->
        RemoveFolderDialog(root, { folders.remove(root) }) { removing = null }
    }
}
