package com.ensignenterprises.audio.pairing

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ensignenterprises.audio.R
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun PairingScreen(
    actions: PairingActions,
    reason: LostConnection?,
) {
    val progress by actions.progress.collectAsStateWithLifecycle()
    val scanner =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let(actions::pair)
        }
    val prompt = stringResource(R.string.scan_prompt)
    val error =
        progress.error ?: when (reason) {
            LostConnection.REVOKED -> R.string.pairing_revoked
            LostConnection.STORAGE -> R.string.pairing_storage
            null -> null
        }
    PairingPanel(
        busy = progress.busy,
        message = error?.let { stringResource(it) },
        actionLabel = stringResource(R.string.scan_qr),
        action = {
            scanner.launch(
                ScanOptions()
                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt(prompt)
                    .setBeepEnabled(false)
                    .setOrientationLocked(false),
            )
        },
    )
}

@Composable
internal fun PairingPanel(
    busy: Boolean = false,
    message: String? = null,
    actionLabel: String? = null,
    action: () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        if (message != null && !busy) Text(message, textAlign = TextAlign.Center)
        if (busy) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface)
        } else if (actionLabel != null) {
            OutlinedButton(onClick = action) {
                Text(actionLabel, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
