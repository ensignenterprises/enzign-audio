package com.ensignenterprises.audio.pairing

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.Wordmark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import retrofit2.HttpException
import javax.net.ssl.SSLException

@Composable
internal fun PairScreen(repository: PairingRepository, reason: LostConnection?, onBack: (() -> Unit)? = null) {
    val saved by repository.saved.collectAsState()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember(reason) { mutableStateOf(when (reason) {
        LostConnection.REVOKED -> "Access was revoked. Create a new pairing link."
        LostConnection.NOT_APPROVED -> "The server’s admin didn’t approve this device. Create a new pairing link."
        LostConnection.STORAGE -> "Can’t read the saved connection. Unlock secure storage and restart, or forget this connection and pair again."
        null -> null
    }) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (busy || link.isBlank() || (reason == LostConnection.STORAGE && saved.records.isEmpty())) return
        busy = true
        error = null
        scope.launch {
            try {
                repository.pair(link.trim(), "Enzign Audio Desktop")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PairingLimitReached) {
                error = "This device already has eight saved profiles."
            } catch (_: IllegalArgumentException) {
                error = "Paste the complete home link starting with enzign-audio://pair."
            } catch (_: SSLException) {
                error = "Server identity check failed. Verify the link on your server."
            } catch (_: HttpException) {
                error = "The server declined this link. Generate a new one and try again."
            } catch (_: Exception) {
                error = "Couldn’t pair. Check your home network and secure storage, then try a fresh link."
            } finally {
                busy = false
            }
        }
    }

    Box(contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Wordmark()
            Spacer(Modifier.height(8.dp))
            Text(if (onBack == null) "Connect to your library" else "Add profile", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            if (onBack == null && saved.records.isNotEmpty()) {
                DesktopProfilePicker(repository, inline = true)
            }
            if (reason == LostConnection.STORAGE && saved.records.isEmpty()) {
                Text(requireNotNull(error), color = MaterialTheme.colorScheme.error)
                Button(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            repository.forgetUnreadable()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "Couldn’t forget the connection. Check secure storage and try again."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Forget saved connection") }
                return@Column
            }
            Text("On your home network, run this on the server. Replace Owner with your profile name.")
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                Text("enzign-audio pair -profile Owner -home-only", Modifier.fillMaxWidth().padding(16.dp), fontFamily = FontFamily.Monospace)
            }
            Text("Copy the pairing link below the QR code. It works once and expires in five minutes.")
            OutlinedTextField(
                link, { link = it.take(2049) }, Modifier.fillMaxWidth(),
                enabled = !busy, singleLine = true, label = { Text("Home pairing link") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = ::submit, enabled = !busy && link.isNotBlank()) {
                Text(if (busy) "Connecting…" else "Connect")
            }
            onBack?.let { TextButton(onClick = it, enabled = !busy) { Text("Back") } }
        }
    }
}
