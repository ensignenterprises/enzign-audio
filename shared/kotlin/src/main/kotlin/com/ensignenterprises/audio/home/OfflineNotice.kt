package com.ensignenterprises.audio.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.downloads.Downloads
import com.ensignenterprises.audio.library.ShelfPage

/** Points to what still plays when the library can't be loaded. */
@Composable
internal fun OfflineNotice(
    downloads: Downloads?,
    shelves: List<ShelfPage>,
    open: () -> Unit,
) {
    if (downloads == null || shelves.none { it.failed }) return
    val state by downloads.state.collectAsState()
    if (state.library.collections.isEmpty()) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Your server can’t be reached. Your downloads still play.")
            TextButton(onClick = open) { Text("Open downloads") }
        }
    }
}
