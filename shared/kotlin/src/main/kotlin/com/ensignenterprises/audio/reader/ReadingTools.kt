@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.EbookMark
import com.ensignenterprises.audio.platform.OnStop
import com.ensignenterprises.audio.playback.PlaybackEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class ReadingTools(
    val document: ReaderDocument,
) {
    var marks by mutableStateOf(document.book.marks)
    var editing by mutableStateOf<EbookMark?>(null)
    var spoken by mutableStateOf<ReaderPosition?>(null)
    var jump by mutableStateOf<ReaderPosition?>(null)
    var voice by mutableStateOf<String?>(null)
    var playing by mutableStateOf(false)

    fun navigate(
        chapter: Int,
        item: Int,
    ) {
        playing = false
        jump = ReaderPosition(chapter, item)
    }

    suspend fun read(
        engine: Narrator,
        start: ReaderPosition,
    ) {
        for (index in start.chapter..document.chapters.lastIndex) {
            val chapter = document.chapters[index]
            val first = if (index == start.chapter) start.item else 0
            for (item in first..chapter.blocks.size) {
                currentCoroutineContext().ensureActive()
                val text = if (item == 0) chapter.title else chapter.blocks[item - 1]
                if (text.isBlank()) continue
                spoken = ReaderPosition(index, item)
                jump = spoken
                engine.speak(checkNotNull(voice), text)
            }
        }
    }
}

@Composable
@Suppress("LongMethod")
internal fun ReadingActions(
    tools: ReadingTools,
    position: ReaderPosition,
    onMarks: (List<EbookMark>) -> Unit,
    player: PlaybackEngine?,
) {
    val platform = LocalReader.current
    var showVoices by remember { mutableStateOf(false) }
    var showMarks by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var voices by remember { mutableStateOf<List<String>?>(null) }
    val engine = remember { lazy { platform.narrator() } }
    DisposableEffect(engine) { onDispose { if (engine.isInitialized()) engine.value.close() } }
    OnStop { tools.playing = false }
    LaunchedEffect(showVoices) {
        if (showVoices) voices = runCatching { engine.value.voices() }.getOrDefault(emptyList())
    }
    LaunchedEffect(tools.playing) {
        if (tools.playing) {
            try {
                withSpeechOwner(player) { tools.read(engine.value, position) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                tools.playing = false
                tools.spoken = null
            }
        }
    }
    Row {
        TextButton(onClick = {
            if (tools.playing) {
                tools.playing = false
            } else if (tools.voice == null) {
                showVoices = true
            } else {
                tools.playing = true
            }
        }) { Text(if (tools.playing) "Stop" else "Read aloud", color = ReaderColors.Accent) }
        TextButton(onClick = { showVoices = true }) { Text("Voice", color = ReaderColors.Accent) }
        TextButton(onClick = { showMarks = true }) { Text("Highlights", color = ReaderColors.Accent) }
    }
    if (error) Text("Narration stopped. Check the installed voice.", color = ReaderColors.Accent)
    if (showVoices) {
        VoicePicker(voices, { showVoices = false }) { name ->
            tools.voice = name
            showVoices = false
            error = false
            tools.playing = true
        }
    }
    if (showMarks) HighlightList(tools) { showMarks = false }
    tools.editing?.let { mark -> EditMark(mark, tools, onMarks) }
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
        onMarks(marks)
        tools.marks = marks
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
private fun HighlightList(
    tools: ReadingTools,
    close: () -> Unit,
) {
    ReaderChoices("Highlights", { close() }) {
        if (tools.marks.isEmpty()) Text("Tap a paragraph to highlight it or add a note.")
        LazyColumn {
            items(tools.marks) { mark ->
                val chapter = tools.document.chapters.getOrNull(mark.chapter)
                val passage = chapter?.blocks?.getOrNull(mark.item - 1)
                ListItem(
                    modifier =
                        Modifier.clickable {
                            chapter?.let { tools.navigate(mark.chapter, mark.item.coerceAtMost(it.blocks.size)) }
                            close()
                            tools.editing = mark
                        },
                    supportingContent = { Text(mark.note) },
                ) { Text(passage?.take(100) ?: "Passage unavailable") }
            }
        }
    }
}

@Composable
private fun VoicePicker(
    options: List<String>?,
    close: () -> Unit,
    select: (String) -> Unit,
) {
    ReaderChoices("Offline voices", close) {
        when {
            options == null -> Text("Finding voices…")
            options.isEmpty() -> Text("Install an offline system voice first. On Linux install espeak-ng.")
            else ->
                LazyColumn {
                    items(options) { name ->
                        ListItem(modifier = Modifier.clickable { select(name) }) { Text(name) }
                    }
                }
        }
    }
}
