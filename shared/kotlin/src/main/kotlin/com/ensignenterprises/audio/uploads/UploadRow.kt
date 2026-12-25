package com.ensignenterprises.audio.uploads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun UploadRow(
    item: UploadItem,
    onDevice: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Outcome(item.state, onDevice)
            Text(item.source.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (val state = item.state) {
            UploadState.Waiting -> LinearProgressIndicator(progress = { 0f }, modifier = Modifier.fillMaxWidth())
            is UploadState.Sending ->
                LinearProgressIndicator(
                    progress = { (state.sent.toFloat() / item.source.size.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            is UploadState.Done -> state.note?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            UploadState.Refused -> Problem("Unsupported file type or size.")
            is UploadState.Failed ->
                Problem(state.detail ?: if (onDevice) "Couldn’t add this file" else "Upload failed")
        }
    }
}

private val UploadState.Done.note get() =
    when {
        existing -> "Already in your library"
        !indexed -> "Uploaded. The file will appear after a library scan."
        else -> null
    }

@Composable
private fun Outcome(
    state: UploadState,
    onDevice: Boolean,
) {
    when (state) {
        is UploadState.Done -> Icon(Icons.Default.CheckCircle, if (onDevice) "Added" else "Uploaded")
        is UploadState.Failed, UploadState.Refused ->
            Icon(Icons.Default.Warning, if (onDevice) "Not added" else "Upload failed")
        is UploadState.Sending, UploadState.Waiting -> Unit
    }
}

@Composable
private fun Problem(text: String) = Text(text, color = MaterialTheme.colorScheme.error)
