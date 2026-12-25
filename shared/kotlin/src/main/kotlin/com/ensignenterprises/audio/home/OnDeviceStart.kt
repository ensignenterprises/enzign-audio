package com.ensignenterprises.audio.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.library.Destination
import com.ensignenterprises.audio.library.LibraryNavigation
import com.ensignenterprises.audio.library.LibraryText
import com.ensignenterprises.audio.library.ShelfPage
import com.ensignenterprises.audio.progress.ServerListening
import com.ensignenterprises.audio.uploads.ImportSteps

/** The home shelves, or where to begin when the library inside this app is empty. */
@Composable
@Suppress("LongParameterList")
internal fun HomePage(
    albums: ShelfPage,
    books: ShelfPage,
    listening: ServerListening,
    nav: LibraryNavigation,
    onDevice: Boolean,
    importSteps: List<String> = emptyList(),
    notice: @Composable () -> Unit = {},
) {
    if (onDevice && albums.empty && books.empty) {
        OnDeviceStart(importSteps) { nav.navigate(Destination.UPLOADS) }
    } else {
        HomeShelf(albums, books, listening, nav::open, nav::navigate, notice)
    }
}

@Composable
private fun OnDeviceStart(
    importSteps: List<String>,
    add: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            LibraryText.ON_DEVICE_EMPTY,
            fontFamily = FontFamily.Serif,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Text(
            LibraryText.ON_DEVICE_EMPTY_HINT,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = add, modifier = Modifier.heightIn(min = 56.dp)) {
            Icon(Icons.Default.Add, null)
            Text(LibraryText.ADD_MUSIC, Modifier.padding(start = 8.dp))
        }
        ImportSteps(importSteps, Modifier.padding(top = 16.dp))
    }
}
