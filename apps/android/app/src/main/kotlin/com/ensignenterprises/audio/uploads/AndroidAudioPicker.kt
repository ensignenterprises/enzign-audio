package com.ensignenterprises.audio.uploads

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object AndroidAudioPicker : AudioPicker {
    @Composable
    override fun rememberPick(onFiles: (List<UploadSource>) -> Unit): () -> Unit {
        val resolver = LocalContext.current.contentResolver
        val scope = rememberCoroutineScope()
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                scope.launch {
                    val files = withContext(Dispatchers.IO) {
                        uris.mapNotNull { uri ->
                            try {
                                PickedFile.of(resolver, uri)
                            } catch (_: SecurityException) {
                                null
                            }
                        }
                    }
                    onFiles(files)
                }
            }
        }
        return { picker.launch(arrayOf("audio/*", "application/octet-stream")) }
    }
}
