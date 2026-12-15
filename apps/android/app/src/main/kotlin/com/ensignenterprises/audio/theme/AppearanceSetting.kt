package com.ensignenterprises.audio.theme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun AppearanceSetting() {
    val appearance = LocalAppearance.current ?: return
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(
                value = appearance.warm,
                role = Role.Switch,
                onValueChange = appearance::select,
            ).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Warm theme")
            val status = if (appearance.warm) "Warm dark colors" else "Following system"
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = appearance.warm, onCheckedChange = null)
    }
}
