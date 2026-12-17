package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.apis.ProgressApi
import com.ensignenterprises.audio.playback.MAX_SAVED_TRACKS
import com.ensignenterprises.audio.playback.PlaybackEngine
import com.ensignenterprises.audio.playback.resumeQueue
import com.ensignenterprises.audio.playback.snapshotQueue
import kotlinx.coroutines.launch

@Composable
internal fun QueueHandoff(
    api: ProgressApi,
    player: PlaybackEngine,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Save here and resume on another device with this profile.") }

    fun transfer(save: Boolean) {
        busy = true
        scope.launch {
            message = if (save) saveQueue(api, player) else resumeSaved(api, player)
            busy = false
        }
    }
    Column(Modifier.padding(horizontal = 20.dp)) {
        Text(message)
        Row {
            TextButton(enabled = !busy, onClick = { transfer(true) }) { Text("Save queue") }
            TextButton(enabled = !busy, onClick = { transfer(false) }) { Text("Resume saved queue") }
        }
    }
}

private suspend fun saveQueue(
    api: ProgressApi,
    player: PlaybackEngine,
): String {
    if (player
            .currentProgress()
            .timeline.items.size !in 1..MAX_SAVED_TRACKS
    ) {
        return "Choose a queue of 1 to $MAX_SAVED_TRACKS tracks."
    }
    val snapshot = player.snapshotQueue()
    return loadLibrary {
        api.savePlaybackQueue(snapshot)
        "Queue saved for this profile."
    } ?: "Couldn’t save the queue. Check your connection and server version."
}

private suspend fun resumeSaved(
    api: ProgressApi,
    player: PlaybackEngine,
): String {
    val queue = loadLibrary { api.getPlaybackQueue() } ?: return "No saved queue available. Check your library."
    return try {
        player.resumeQueue(queue)
        "Resumed the saved queue."
    } catch (_: IllegalArgumentException) {
        "This queue can’t be played."
    }
}
