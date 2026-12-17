package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LibraryTabs(
    page: Destination,
    navigate: (Destination) -> Unit,
) {
    Row(Modifier.fillMaxWidth()) {
        libraryTabs.forEach { (tab, image) ->
            val selected = page.selectedTab() == tab
            val color = MaterialTheme.colorScheme
            Column(
                Modifier
                    .weight(1f)
                    .selectable(selected, role = Role.Tab) {
                        navigate(tab)
                    }.padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(image, null, tint = if (selected) color.primary else color.onSurfaceVariant)
                Text(
                    tab.label,
                    fontSize = 11.sp,
                    color = if (selected) color.onSurface else color.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
