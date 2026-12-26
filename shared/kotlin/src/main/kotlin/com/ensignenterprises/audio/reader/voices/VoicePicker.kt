@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ensignenterprises.audio.reader.LocalReader
import com.ensignenterprises.audio.reader.ReaderChoices
import com.ensignenterprises.audio.reader.kokoro.KokoroVoice
import com.ensignenterprises.audio.reader.recommendedVoices
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
internal fun VoicePicker(
    options: List<String>?,
    close: () -> Unit,
    onAdd: () -> Unit,
    onRemoved: (String) -> Unit,
    select: (String) -> Unit,
) {
    val studio = LocalReader.current.voices.studio
    val saved by produceState(emptyList<CustomVoice>(), studio, options) { value = studio.saved() }
    val supported by produceState<Boolean?>(null, studio) { value = studio.supported() }
    var expanded by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<CustomVoice?>(null) }
    ReaderChoices("Offline voices", close) {
        when (supported) {
            true -> TextButton(onClick = onAdd) { Text("Add custom voice") }
            false -> Text("Custom voices need the natural voices, which aren’t available on this device.")
            null -> Unit
        }
        when {
            options == null -> Text("Finding voices…")
            options.isEmpty() -> Text("No voices available. Install an offline system voice to read aloud.")
            else ->
                LazyColumn {
                    items(saved.filter { it.id in options }, key = CustomVoice::id) { voice ->
                        ListItem(
                            modifier = Modifier.clickable { select(voice.id) },
                            supportingContent = { Text("Custom voice") },
                            trailingContent = { TextButton(onClick = { removing = voice }) { Text("Remove") } },
                        ) { Text(voice.name) }
                    }
                    val bundled = options.filterNot(KokoroVoice::isCustom)
                    val top = recommendedVoices.filter { it in bundled }
                    val visible = if (top.isEmpty() || expanded) bundled else top
                    items(visible) { name ->
                        ListItem(modifier = Modifier.clickable { select(name) }) { Text(name) }
                    }
                    if (visible.size < bundled.size) {
                        item { TextButton(onClick = { expanded = true }) { Text("All voices") } }
                    }
                }
        }
    }
    removing?.let { voice ->
        RemoveVoice(voice, studio, close = { removing = null }) { onRemoved(voice.id) }
    }
}

@Composable
private fun RemoveVoice(
    voice: CustomVoice,
    studio: VoiceStudio,
    close: () -> Unit,
    onRemoved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var failed by remember(voice) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Remove “${voice.name}”?") },
        text = {
            Text(
                if (failed) "Couldn’t remove this voice. Try again." else "This deletes the voice from this device.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    try {
                        studio.remove(voice.id)
                        onRemoved()
                        close()
                    } catch (_: IOException) {
                        failed = true
                    }
                }
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
