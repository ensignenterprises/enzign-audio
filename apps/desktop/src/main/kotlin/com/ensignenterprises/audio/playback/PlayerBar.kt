package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PlayerBar(queue: PlaybackQueue) {
    val state by queue.state.collectAsState()
    val track = state.track ?: return
    val progress = state.progress
    val duration = track.durationMs.coerceAtLeast(1)
    var drag by remember(track) { mutableStateOf<Float?>(null) }
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(24.dp, 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(track.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    when {
                        state.failed -> Text("Playback failed. Check the connection or try another track.", color = MaterialTheme.colorScheme.error)
                        !progress.ready && !progress.ended -> Text("Loading audio…")
                        else -> track.artist?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
                TextButton(onClick = queue::previous) { Text("Previous") }
                Button(onClick = { queue.toggle() }) {
                    Text(when {
                        state.failed -> "Retry"
                        state.paused || progress.ended -> "Play"
                        else -> "Pause"
                    })
                }
                TextButton(onClick = queue::next, enabled = state.hasNext) { Text("Next") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(elapsed(drag?.toLong() ?: progress.position))
                Slider(
                    value = drag ?: progress.position.toFloat(),
                    valueRange = 0f..duration.toFloat(),
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        drag?.let { queue.seek(it.toLong()) }
                        drag = null
                    },
                    enabled = state.active && progress.ready,
                    modifier = Modifier.weight(1f),
                )
                Text(elapsed(duration))
            }
        }
    }
}
