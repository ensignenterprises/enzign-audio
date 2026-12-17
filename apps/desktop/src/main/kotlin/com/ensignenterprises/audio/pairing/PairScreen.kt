package com.ensignenterprises.audio.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.Wordmark
import com.ensignenterprises.audio.profile.SavedProfileRows

@Composable
internal fun PairScreen(
    actions: PairingActions,
    reason: LostConnection?,
    onBack: (() -> Unit)? = null,
    adding: Boolean = false,
) {
    val saved by actions.saved.collectAsState()
    val progress by actions.progress.collectAsState()
    val recoverStorage = reason == LostConnection.STORAGE && saved.records.isEmpty()
    var link by remember { mutableStateOf("") }

    Box(contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Wordmark()
            Text(
                if (adding) PairingText.ADD_PROFILE else "Connect to your library",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            if (!adding) SavedProfileRows(actions, null, saved)
            if (recoverStorage) {
                Text(progress.error ?: "Couldn’t read saved pairings. Unlock secure storage or forget the connection.")
                Button(enabled = !progress.busy, onClick = actions::forgetUnreadable) { Text("Forget saved connection") }
            } else {
                HomeLinkInput(link, { link = it }, progress) { actions.pair(link.trim()) }
                (progress.error ?: reason?.message)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            onBack?.let { TextButton(onClick = it, enabled = !progress.busy) { Text("Back") } }
        }
    }
}

@Composable
private fun HomeLinkInput(link: String, edit: (String) -> Unit, progress: PairingProgress, submit: () -> Unit) {
    Text("On your home network, run this on the server. Replace Owner with your profile name.")
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Text("enzign-audio pair -profile Owner -home-only", Modifier.fillMaxWidth().padding(16.dp), fontFamily = FontFamily.Monospace)
    }
    Text("Copy the pairing link below the QR code. It works once and expires in five minutes.")
    val ready = !progress.busy && link.isNotBlank()
    OutlinedTextField(
        link, { edit(it.take(2049)) }, Modifier.fillMaxWidth(),
        enabled = !progress.busy, singleLine = true, label = { Text("Home pairing link") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { if (ready) submit() }),
    )
    Button(onClick = submit, enabled = ready) { Text(if (progress.busy) "Connecting…" else "Connect") }
}
