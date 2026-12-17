package com.ensignenterprises.audio.pairing

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.ProfileRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DesktopProfilePicker(
    repository: PairingRepository,
    onAdd: (() -> Unit)? = null,
    inline: Boolean = false,
) {
    val saved by repository.saved.collectAsState()
    val session by repository.state.collectAsState()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SavedPairing?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = failure
            } finally {
                busy = false
            }
        }
    }

    val profiles: @Composable () -> Unit = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
            for (entry in saved.records) {
                val active = entry.id == saved.activeId && session !is PairingState.Unpaired
                ContextMenuArea(items = { listOf(ContextMenuItem("Remove") { removing = entry }) }) {
                    ListItem(
                        supportingContent = if (saved.spansServers) {
                            { Text(entry.serverLabel ?: "Server ${entry.serverId.take(6)}") }
                        } else null,
                        leadingContent = {
                            if (entry.role == ProfileRole.admin) Icon(Icons.Default.Lock, "Admin")
                            else Icon(Icons.Default.AccountCircle, null)
                        },
                        trailingContent = if (active) {
                            { Icon(Icons.Default.Check, "Active") }
                        } else null,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !busy && !active) {
                            run("Couldn’t open the saved profile.") {
                                repository.switchTo(entry.id)
                                open = false
                            }
                        },
                    ) { Text(entry.displayName ?: "Saved profile") }
                }
            }
            if (onAdd != null) {
                if (saved.records.size == MAX_SAVED_PAIRINGS) {
                    Text("This device already has eight saved profiles.")
                } else {
                    ListItem(
                        leadingContent = { Icon(Icons.Default.Add, null) },
                        modifier = Modifier.clickable(enabled = !busy) {
                            open = false
                            onAdd()
                        },
                    ) { Text("Add profile") }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (inline) {
        profiles()
    } else {
        TextButton(onClick = { open = true }) {
            Icon(Icons.Default.AccountCircle, null)
            Text(saved.active?.displayName ?: "Profiles")
            Icon(Icons.Default.KeyboardArrowDown, "Profiles")
        }
        if (open) {
            AlertDialog(
                onDismissRequest = { if (!busy) open = false },
                title = { Text("Profiles") },
                text = profiles,
                confirmButton = { TextButton(onClick = { open = false }, enabled = !busy) { Text("Close") } },
            )
        }
    }
    removing?.let { entry ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(entry.displayName ?: "Saved profile") },
            text = { Text("Remove this profile from this computer?") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    run("Couldn’t remove the saved profile.") { repository.remove(entry.id) }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}
