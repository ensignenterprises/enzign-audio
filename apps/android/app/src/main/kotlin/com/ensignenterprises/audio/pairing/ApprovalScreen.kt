package com.ensignenterprises.audio.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.R

/** Shown while the server's admin has not approved this phone (ADR 0015). */
@Composable
internal fun ApprovalScreen(
    fingerprint: String,
    onCancel: () -> Unit,
    profiles: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.awaiting_approval), textAlign = TextAlign.Center)
        Text(fingerprint, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
        CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurface)
        profiles()
        TextButton(onClick = onCancel) {
            Text(stringResource(R.string.cancel_pairing), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}
