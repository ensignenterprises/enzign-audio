@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.EbookBookmark
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.platform.LocalPreferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A place to scroll to: in the middle to follow the voice, or at the top to read on from. */
internal data class ReaderJump(
    val position: ReaderPosition,
    val centered: Boolean = false,
)

internal class ReadingTools(
    val document: ReaderDocument,
    private val shared: SharedReading? = null,
    private val device: DeviceBookmarks? = null,
) {
    private var localMarks by mutableStateOf(document.book.marks)
    var marks: List<EbookMark>
        get() = shared?.marks ?: localMarks
        set(value) {
            if (shared == null) localMarks = value else shared.marks = value
        }
    private var ownBookmarks by mutableStateOf(device?.get(document.key).orEmpty())
    val bookmarks: List<EbookBookmark> get() = shared?.bookmarks ?: ownBookmarks

    /** Keeps the bookmarks of a book on this device. Those of a shared book go through its place. */
    fun keepBookmarks(next: List<EbookBookmark>) {
        ownBookmarks = next
        device?.set(document.key, next)
    }

    /** The narration dialog that is open. */
    var choice by mutableStateOf<String?>(null)
    var editing by mutableStateOf<EbookMark?>(null)
    var jump by mutableStateOf<ReaderJump?>(null)
    var picked by mutableStateOf<ReaderPosition?>(null)
    val search = ReaderSearching(document)
}

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod")
internal fun ReadingActions(
    tools: ReadingTools,
    narration: ReaderNarration,
    position: ReaderPosition,
    onMarks: (List<EbookMark>) -> Unit,
    onPosition: suspend (ReaderPosition) -> Unit,
    shared: SharedReading?,
    onStarted: (ReaderPosition) -> Unit,
    bar: @Composable (playing: Boolean, toggle: () -> Unit) -> Unit,
) {
    val preferencesFor = LocalPreferences.current
    val narratorChoice = remember(preferencesFor) { NarratorChoice(preferencesFor("reader-listening")) }
    var voices by remember { mutableStateOf<List<String>?>(null) }
    var pending by remember { mutableStateOf<ReaderPosition?>(null) }
    var choice by tools::choice
    val active = narration.document?.key == tools.document.key
    val playing = active && narration.playing

    fun read(at: ReaderPosition) {
        val name = voices?.let(narratorChoice::resolve)
        if (name == null) {
            pending = at
            choice = "Automatic"
        } else {
            narration.voice = name
            onStarted(at)
            narration.start(tools.document, at, onPosition, shared)
        }
    }

    LaunchedEffect(tools.picked) {
        tools.picked?.let { read(it) }
        tools.picked = null
    }
    LaunchedEffect(choice) {
        if (choice == "Voice" || choice == "Automatic") {
            val available = runCatching { narration.voices() }.getOrDefault(emptyList())
            currentCoroutineContext().ensureActive()
            voices = available
            if (choice == "Automatic") {
                if (available.isEmpty()) {
                    choice = "Voice"
                } else {
                    choice = null
                    pending?.let { read(it) }
                    pending = null
                }
            }
        }
    }
    if (choice == "Automatic") {
        TextButton(onClick = {
            pending = null
            choice = null
        }) { Text("Preparing narration… Cancel", color = ReaderColors.Accent) }
    }
    bar(playing) { if (playing) narration.pause() else read(position) }
    if (active) {
        val failure = "Narration stopped. Check the installed voice.".takeIf { narration.failed }
        val notice = narration.fallbackNotice ?: failure
        notice?.let { Text(it, color = ReaderColors.Accent) }
    }
    val close = {
        choice = null
        pending = null
    }
    when (choice) {
        "Voice" ->
            VoicePicker(voices, close) { name ->
                narratorChoice.select(name)
                narration.voice = name
                val at = pending ?: narration.position?.takeIf { playing }
                close()
                if (at != null) read(at)
            }
        "Speed" -> NarrationSpeed(narration, close)
        "Sleep" -> NarrationSleep(narration, close)
    }
    tools.editing?.let { mark -> EditMark(mark, tools, onMarks) }
}

@Composable
private fun NarrationSpeed(
    narration: ReaderNarration,
    close: () -> Unit,
) {
    ReaderChoices("Narration speed", close) {
        Text("${narration.speed}×")
        var speed by remember(narration.speed) { mutableStateOf(narration.speed) }
        Slider(
            value = speed,
            onValueChange = { speed = it },
            onValueChangeFinished = { narration.rate(speed) },
            valueRange = 0.5f..3f,
            steps = 9,
        )
        Row(horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(1f, 1.25f, 1.5f, 2f).forEach {
                TextButton(onClick = { narration.rate(it) }) { Text("$it×") }
            }
        }
    }
}

@Composable
private fun NarrationSleep(
    narration: ReaderNarration,
    close: () -> Unit,
) {
    ReaderChoices("Sleep timer", close) {
        ReaderSleep.entries.forEach { option ->
            TextButton(onClick = {
                narration.setSleepTimer(option)
                close()
            }) {
                Text(if (option == narration.sleep) "${option.label} ✓" else option.label)
            }
        }
    }
}

@Composable
private fun ReaderChoices(
    title: String,
    close: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 360.dp)) { content() } },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun EditMark(
    mark: EbookMark,
    tools: ReadingTools,
    onMarks: (List<EbookMark>) -> Unit,
) {
    var note by remember(mark) { mutableStateOf(mark.note) }
    val others = tools.marks.filterNot { it.chapter == mark.chapter && it.item == mark.item }

    fun save(marks: List<EbookMark>) {
        tools.marks = marks
        onMarks(marks)
        tools.editing = null
    }
    AlertDialog(
        onDismissRequest = { tools.editing = null },
        title = { Text("Highlight paragraph") },
        text = {
            Column {
                OutlinedTextField(note, { note = it.take(512) }, label = { Text("Optional note") })
                if (others.size >= 100) Text("Remove a highlight to add another.")
            }
        },
        confirmButton = {
            TextButton(onClick = { save(others + mark.copy(note = note)) }, enabled = others.size < 100) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (mark in tools.marks) TextButton(onClick = { save(others) }) { Text("Remove") }
                TextButton(onClick = { tools.editing = null }) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun VoicePicker(
    options: List<String>?,
    close: () -> Unit,
    select: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ReaderChoices("Offline voices", close) {
        when {
            options == null -> Text("Finding voices…")
            options.isEmpty() -> Text("No voices available. Install an offline system voice to read aloud.")
            else ->
                LazyColumn {
                    val top = recommendedVoices.filter { it in options }
                    val visible = if (top.isEmpty() || expanded) options else top
                    items(visible) { name ->
                        ListItem(modifier = Modifier.clickable { select(name) }) { Text(name) }
                    }
                    if (visible.size < options.size) {
                        item { TextButton(onClick = { expanded = true }) { Text("All voices") } }
                    }
                }
        }
    }
}
