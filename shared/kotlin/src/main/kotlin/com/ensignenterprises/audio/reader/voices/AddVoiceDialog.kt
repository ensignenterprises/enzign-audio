@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.ensignenterprises.audio.platform.OnStop
import com.ensignenterprises.audio.reader.LocalReader

@Composable
internal fun AddVoiceDialog(
    solo: suspend (suspend () -> Unit) -> Boolean,
    close: () -> Unit,
    onSaved: (CustomVoice) -> Unit,
) {
    val platform = LocalReader.current.voices
    val scope = rememberCoroutineScope()
    val saved by rememberUpdatedState(onSaved)
    val draft = remember(platform) { VoiceDraft(scope, platform.studio, solo) { saved(it) } }
    DisposableEffect(draft) { onDispose(draft::close) }
    OnStop(draft::interrupt)
    platform.KeepRecording()
    AlertDialog(
        onDismissRequest = close,
        // A stray tap must not throw away a recording.
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text("Add custom voice") },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { VoiceSteps(draft, platform) }
        },
        confirmButton = {
            TextButton(
                onClick = draft::save,
                enabled = draft.canSave,
            ) { Text("Save and use") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
private fun VoiceSteps(
    draft: VoiceDraft,
    platform: VoicePlatform,
) {
    val record =
        platform.rememberMicrophone(onReady = draft::record) {
            draft.explain("Allow the microphone in settings to record, or import a recording instead.")
        }
    val import =
        platform.rememberAudioImport(onImport = draft::import, consume = draft::consume) {
            draft.explain("The file picker isn’t available.")
        }
    val clip = draft.clip
    val idle = draft.task == null
    if (draft.task != VoiceTask.RECORDING) {
        Text(
            "Use $MIN_CLIP_SECONDS to $MAX_CLIP_SECONDS seconds of one person speaking English in a quiet place. " +
                "The voice will sound similar to the speaker.",
        )
        Text("Only add your own voice, or one you have permission to use.")
        Text("Everything happens on this device. The recording is discarded when you finish.")
    }
    if (clip == null) {
        Text("Read this aloud", style = MaterialTheme.typography.labelLarge)
        Text(VOICE_SCRIPT, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.bodyLarge)
    }
    TaskStatus(draft)
    if (idle) {
        FlowRow {
            if (clip == null) {
                TextButton(onClick = record) { Text("Record") }
            } else {
                TextButton(onClick = draft::listen) { Text("Listen") }
                TextButton(onClick = record) { Text("Retry") }
            }
            TextButton(onClick = import) { Text(platform.importLabel) }
        }
    }
    if (clip != null) {
        Text("Recording ready · ${clip.seconds} seconds")
        OutlinedTextField(
            draft.name,
            draft::rename,
            Modifier.fillMaxWidth(),
            label = { Text("Voice name") },
            singleLine = true,
        )
        Text("“$VOICE_PREVIEW”")
        TextButton(onClick = draft::preview, enabled = idle) { Text("Hear a preview") }
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(draft.allowed, enabled = idle, role = Role.Checkbox) { draft.allowed = it },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(draft.allowed, onCheckedChange = null, enabled = idle)
            Text(VOICE_PERMISSION)
        }
    }
}

@Composable
private fun TaskStatus(draft: VoiceDraft) {
    val task = draft.task
    if (task == VoiceTask.RECORDING) {
        val seconds = draft.elapsed.toInt()
        Text("Recording ${clock(seconds)} of ${clock(MAX_CLIP_SECONDS)}")
        LinearProgressIndicator(progress = { draft.elapsed / MAX_CLIP_SECONDS }, modifier = Modifier.fillMaxWidth())
    } else if (task != null) {
        Text(task.label)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (task == VoiceTask.RECORDING || task == VoiceTask.LISTENING || task == VoiceTask.PREVIEWING) {
        TextButton(onClick = draft::stop) { Text("Stop") }
    }
    draft.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}

private fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
