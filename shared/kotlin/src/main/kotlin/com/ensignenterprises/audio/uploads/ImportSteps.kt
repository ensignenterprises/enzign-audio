package com.ensignenterprises.audio.uploads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** How to get music onto this device before the app can add it. */
@Composable
internal fun ImportSteps(
    steps: List<String>,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Is your music on a computer?",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        steps.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${index + 1}.", color = MaterialTheme.colorScheme.primary)
                Text(step, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
