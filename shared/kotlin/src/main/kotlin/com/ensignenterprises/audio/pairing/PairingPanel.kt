package com.ensignenterprises.audio.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The notice that explains why the phone is no longer paired. */
internal val LostConnection.message: String
    get() =
        when (this) {
            LostConnection.REVOKED -> PairingText.PAIRING_REVOKED
            LostConnection.STORAGE -> PairingText.PAIRING_STORAGE
            LostConnection.NOT_APPROVED -> PairingText.PAIRING_NOT_APPROVED
            LostConnection.ON_DEVICE -> PairingText.ON_DEVICE_FAILED
        }

@Composable
internal fun PairingPanel(
    busy: Boolean = false,
    message: String? = null,
    primary: PanelAction? = null,
    secondary: List<PanelAction> = emptyList(),
    heading: @Composable () -> Unit = { PairingTitle(PairingText.APP_NAME) },
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        heading()
        if (message != null && !busy) Text(message, textAlign = TextAlign.Center)
        if (busy) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface)
        } else {
            primary?.let {
                OutlinedButton(onClick = it.onClick) {
                    Text(it.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
            secondary.forEach {
                TextButton(onClick = it.onClick) {
                    Text(it.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
internal fun PairingTitle(title: String) {
    Text(title, style = MaterialTheme.typography.headlineMedium)
}

/** A second, quieter choice on a pairing panel. */
internal class PanelAction(
    val label: String,
    val onClick: () -> Unit,
)
