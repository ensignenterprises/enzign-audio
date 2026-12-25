package com.ensignenterprises.audio.uploads

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** "Adding 12 of 340" while files are left, then what became of them. */
internal fun uploadSummary(
    counts: UploadCounts,
    onDevice: Boolean,
): String {
    if (counts.busy) return "${if (onDevice) "Adding" else "Uploading"} ${counts.finished + 1} of ${counts.total}"
    val done = if (onDevice) "added" else "uploaded"
    return listOf(counts.added to done, counts.existing to "already in your library", counts.failed to "not $done")
        .filter { (count, _) -> count > 0 }
        .joinToString(" · ") { (count, what) -> "$count $what" }
}

/** Where the whole queue is, with the ways to stop it or go on. */
@Composable
internal fun UploadProgress(uploads: Uploads) {
    val counts = uploads.counts
    if (counts.total == 0) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                uploadSummary(counts, uploads.onDevice),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
            )
            if (uploads.noSpace) TextButton(uploads::start) { Text("Try again") }
            if (counts.busy) {
                TextButton(uploads::stop) { Text("Stop") }
            } else {
                TextButton(uploads::clearFinished) { Text("Clear") }
            }
        }
        if (counts.busy) {
            LinearProgressIndicator(
                progress = { counts.finished.toFloat() / counts.total },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (uploads.noSpace) {
            Text(
                "There isn’t enough free space on this device. Make some room, then try again.",
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.error,
            )
        } else if (counts.busy && uploads.onDevice) {
            Text(
                "Keep the app open until it’s done. If it closes, adding goes on the next time you open it.",
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
