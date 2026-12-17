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

@Composable
internal fun SleepMenu(
    timer: SleepControl,
    book: Boolean,
) {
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
    player: PlaybackEngine,
    progress: PlaybackProgress,
) {
    val (label, next) =
        when (progress.repeat) {
            RepeatMode.ALL -> "Repeat all" to RepeatMode.ONE
            RepeatMode.ONE -> "Repeat one" to RepeatMode.OFF
            else -> "Repeat off" to RepeatMode.ALL
        }
    TextButton(
        onClick = { player.setRepeat(next) },
        enabled = progress.commands.contains(PlaybackCommand.REPEAT),
    ) {
        Text(label)
    }
}

@Composable
internal fun QueueActions(
    player: PlaybackEngine,
    progress: PlaybackProgress,
    cue: PlaybackCue,
) {
    if (progress.isBook || !progress.commands.contains(PlaybackCommand.EDIT_QUEUE)) return
    var open by remember(progress.timeline, progress.shuffle) { mutableStateOf(false) }
    val index = cue.mediaItemIndex
    val count = progress.timeline.items.size
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Edit ${cue.title}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (progress.shuffle) {
                DropdownMenuItem(text = { Text("Turn off shuffle to reorder") }, onClick = {
                    player.setShuffle(false)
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
