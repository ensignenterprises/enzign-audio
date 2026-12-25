package com.ensignenterprises.audio.uploads

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.ensignenterprises.audio.connection.onDeviceLibraryFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object AndroidAudioPicker : AudioPicker {
    override val steps =
        listOf(
            "Connect this phone to the computer with a USB cable.",
            "On the phone, open the USB notification and choose File transfer.",
            "On the computer, open the phone and copy your songs into its Music folder. " +
                "A Mac needs a file transfer app for Android first.",
            "Back here, tap Add music, then Choose a folder, and pick Music.",
        )

    @Composable
    override fun rememberPick(onPick: (AudioPick) -> Unit): () -> Unit {
        // The files are read long after this screen may be gone.
        val resolver = LocalContext.current.applicationContext.contentResolver
        val scope = rememberCoroutineScope()
        val picker =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                if (uris.isNotEmpty()) {
                    scope.launch { onPick(withContext(Dispatchers.IO) { AudioPick(filesAt(resolver, uris)) }) }
                }
            }
        return { picker.launch(arrayOf("audio/*", "application/octet-stream")) }
    }

    @Composable
    override fun rememberPickFolder(
        onReading: () -> Unit,
        onPick: (AudioPick) -> Unit,
    ): () -> Unit {
        val resolver = LocalContext.current.applicationContext.contentResolver
        val scope = rememberCoroutineScope()
        val picker =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
                if (tree != null) {
                    onReading()
                    scope.launch { onPick(withContext(Dispatchers.IO) { PickedTree(resolver, tree).read() }) }
                }
            }
        return { picker.launch(null) }
    }

    @Composable
    override fun rememberSaved(): SavedImports {
        val context = LocalContext.current.applicationContext
        return remember(context) {
            val access = PickedFileAccess(context.contentResolver)
            SavedImports(onDeviceLibraryFolder(context).resolve("adding.json"), access)
        }
    }

    private fun filesAt(
        resolver: ContentResolver,
        uris: List<Uri>,
    ) = uris.mapNotNull { uri ->
        try {
            PickedFile.of(resolver, uri)
        } catch (_: SecurityException) {
            null
        }
    }
}
