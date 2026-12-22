package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.connection.DeviceConnection
import com.ensignenterprises.audio.library.loadLibrary
import com.ensignenterprises.audio.platform.LocalPreferences
import com.ensignenterprises.audio.platform.ShelfPreferences
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

private const val VOICE_CLEANUP = "voice-cleanup"

/**
 * Null until the paired server says that it can clean voices. Keep it where it
 * outlives the player bar, which is not on every page.
 */
@Composable
internal fun rememberVoiceCleanup(
    player: PlaybackEngine,
    connection: DeviceConnection,
): VoiceCleanup? {
    val preferencesFor = LocalPreferences.current
    val scope = rememberCoroutineScope()
    val cleanup =
        remember(player, connection) {
            val preferences = preferencesFor(playbackPreferencesKey(connection.libraryKey))
            VoiceCleanup(player, connection.library, CleanVoices(preferences), scope)
        }
    var capable by remember(connection) { mutableStateOf<Boolean?>(null) }
    // Ask again with the next story if the server could not be reached.
    LaunchedEffect(player, connection) {
        player.progress.map { it.item?.bookId }.distinctUntilChanged().filterNotNull().collect {
            if (capable == null) {
                capable = loadLibrary { connection.system.getSystemInfo() }?.capabilities?.contains(VOICE_CLEANUP)
            }
        }
    }
    // Android rebuilds the screen when it turns. Don't leave the story paused.
    DisposableEffect(cleanup) { onDispose(cleanup::stopWaiting) }
    return cleanup.takeIf { capable == true }
}

@Composable
internal fun VoiceCleanupControl(
    cleanup: VoiceCleanup,
    preferences: ShelfPreferences,
    progress: PlaybackProgress,
) {
    val book = progress.item?.bookId ?: return
    val on by remember(cleanup, preferences, book) {
        preferences.changes.map { cleanup.isOn(book) }
    }.collectAsState(cleanup.isOn(book))
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (cleanup.preparing == book) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(CLEANING_UP, style = MaterialTheme.typography.bodyMedium)
                if (progress.showPlay) {
                    TextButton(onClick = cleanup::keepListening) { Text("Keep listening") }
                }
                TextButton(onClick = cleanup::turnOff) { Text("Cancel") }
            }
        } else {
            FilterChip(
                selected = on,
                onClick = { if (on) cleanup.turnOff() else cleanup.turnOn() },
                label = { Text("Clean up voice") },
            )
        }
        if (cleanup.failed == book) {
            Text(
                "Couldn’t clean up this recording. You’re hearing the original.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

internal const val CLEANING_UP = "Cleaning up…"
