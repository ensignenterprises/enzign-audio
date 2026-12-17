package com.ensignenterprises.audio.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.platform.LocalOpenUri

/** The public privacy policy, the same page the Play listing links to. */
internal const val PRIVACY_POLICY_URL = "https://ensignenterprises.com/apps/enzign-audio/privacy/"

/** A row that opens the privacy policy in the phone's browser. */
@Composable
internal fun PrivacyPolicyLink() {
    val openUri = LocalOpenUri.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) {
                openUri(PRIVACY_POLICY_URL)
            }.padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Info, null)
        Text(LibraryText.PRIVACY_POLICY)
    }
}
