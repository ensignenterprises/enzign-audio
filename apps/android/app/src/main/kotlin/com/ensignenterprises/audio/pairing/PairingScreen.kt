package com.ensignenterprises.audio.pairing

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    var pasteEmpty by remember { mutableStateOf(false) }
    val scanner =
        rememberLauncherForActivityResult(ScanContract()) { result ->
            result.contents?.let(actions::pair)
        }
    val prompt = stringResource(R.string.scan_prompt)
    val error =
        progress.error ?: R.string.paste_empty.takeIf { pasteEmpty } ?: reason?.message
    PairingPanel(
        busy = progress.busy,
        message = error?.let { stringResource(it) },
        actionLabel = stringResource(R.string.scan_qr),
        // A friend away from home receives the invite as a link they can't scan.
        secondary =
            PanelAction(stringResource(R.string.paste_invite)) {
                val text =
                    clipboard
                        ?.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.text
                        ?.toString()
                pasteEmpty = text.isNullOrBlank()
                text?.takeIf { it.isNotBlank() }?.let(actions::pair)
            },
        action = {
            pasteEmpty = false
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

/** The notice that explains why the phone is no longer paired. */
@get:StringRes
internal val LostConnection.message: Int
    get() =
        when (this) {
            LostConnection.REVOKED -> R.string.pairing_revoked
            LostConnection.STORAGE -> R.string.pairing_storage
            LostConnection.NOT_APPROVED -> R.string.pairing_not_approved
        }

@Composable
internal fun PairingPanel(
    busy: Boolean = false,
    message: String? = null,
    actionLabel: String? = null,
    action: () -> Unit = {},
    secondary: PanelAction? = null,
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
            if (secondary != null) {
                TextButton(onClick = secondary.onClick) {
                    Text(secondary.label, color = MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

/** A second, quieter choice on a pairing panel. */
internal class PanelAction(
    val label: String,
    val onClick: () -> Unit,
)
