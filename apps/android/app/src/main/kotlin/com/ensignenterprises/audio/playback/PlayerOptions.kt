package com.ensignenterprises.audio.playback

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.Player
import com.ensignenterprises.audio.AudioApplication

@Composable
internal fun SleepMenu(book: Boolean) {
    val timer = (LocalContext.current.applicationContext as AudioApplication).sleepTimer
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(timer.label ?: "Sleep timer") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            sleepMinutes.forEach { count ->
                DropdownMenuItem(text = { Text("$count minutes") }, onClick = {
                    timer.minutes(count)
                    open = false
                })
            }
            DropdownMenuItem(text = { Text(if (book) "End of chapter" else "End of track") }, onClick = {
                timer.endOfChapter(book)
                open = false
            })
            if (timer.label != null) {
                DropdownMenuItem(text = { Text("Cancel timer") }, onClick = {
                    timer.cancel()
                    open = false
                })
            }
        }
    }
}

@Composable
internal fun RepeatButton(
    player: Player,
    progress: PlaybackProgress,
) {
    val (label, next) =
        when (progress.repeat) {
            Player.REPEAT_MODE_ALL -> "Repeat all" to Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> "Repeat one" to Player.REPEAT_MODE_OFF
            else -> "Repeat off" to Player.REPEAT_MODE_ALL
        }
    TextButton(
        onClick = { player.repeatMode = next },
        enabled = progress.commands.contains(Player.COMMAND_SET_REPEAT_MODE),
    ) {
        Text(label)
    }
}

@Composable
internal fun QueueActions(
    player: Player,
    progress: PlaybackProgress,
    cue: PlaybackCue,
) {
    if (progress.isBook || !progress.commands.contains(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
    var open by remember(progress.timeline, progress.shuffle) { mutableStateOf(false) }
    val index = cue.mediaItemIndex
    val count = progress.timeline.windowCount
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Edit ${cue.title}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (progress.shuffle) {
                DropdownMenuItem(text = { Text("Turn off shuffle to reorder") }, onClick = {
                    player.shuffleModeEnabled = false
                    open = false
                })
            } else {
                if (index > 0) {
                    DropdownMenuItem(text = { Text("Move up") }, onClick = {
                        player.moveMediaItem(index, index - 1)
                        open = false
                    })
                }
                if (index + 1 < count) {
                    DropdownMenuItem(text = { Text("Move down") }, onClick = {
                        player.moveMediaItem(index, index + 1)
                        open = false
                    })
                }
            }
            DropdownMenuItem(text = { Text("Remove from queue") }, onClick = {
                player.removeMediaItem(index)
                open = false
            })
        }
    }
}

@Suppress("MagicNumber")
private val sleepMinutes = listOf(5, 10, 15, 30, 45, 60)
