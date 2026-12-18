package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun ReaderContents(
    chapters: List<ReaderChapter>,
    current: Int,
    onClose: () -> Unit,
    onChapter: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Chapters") },
        text = {
            LazyColumn(
                Modifier.heightIn(max = 360.dp),
                state = rememberLazyListState(current),
            ) {
                itemsIndexed(chapters) { index, chapter ->
                    ListItem(
                        modifier =
                            Modifier
                                .semantics { selected = index == current }
                                .clickable(role = Role.Button) { onChapter(index) },
                    ) { Text(chapter.title) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

@Composable
internal fun ReaderAppearance(
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Reading appearance") },
        text = {
            Column {
                Text("Typeface")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderFont.entries.forEach { font ->
                        FilterChip(
                            selected = settings.font == font,
                            onClick = { onSettings(settings.copy(font = font)) },
                            label = { Text(if (font == ReaderFont.SERIF) "Serif" else "Sans serif") },
                        )
                    }
                }
                Text("Text size", Modifier.padding(top = 12.dp))
                SizeControls(settings.size) { onSettings(settings.copy(size = it)) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Dim words already read", Modifier.weight(1f))
                    Switch(settings.dimRead, { onSettings(settings.copy(dimRead = it)) })
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

@Composable
private fun SizeControls(
    size: ReaderTextSize,
    onSize: (ReaderTextSize) -> Unit,
) {
    val sizes = ReaderTextSize.entries
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        TextButton(
            onClick = { onSize(sizes[size.ordinal - 1]) },
            enabled = size.ordinal > 0,
            modifier = Modifier.semantics { contentDescription = "Decrease text size" },
        ) { Text("−") }
        Text("${size.points} sp")
        TextButton(
            onClick = { onSize(sizes[size.ordinal + 1]) },
            enabled = size.ordinal < sizes.lastIndex,
            modifier = Modifier.semantics { contentDescription = "Increase text size" },
        ) { Text("+") }
    }
}
