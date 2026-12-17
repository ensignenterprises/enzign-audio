package com.ensignenterprises.audio.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.api.models.LibraryTrack

@Composable
internal fun DetailSearch(
    query: String,
    update: (String) -> Unit,
    label: String = "Search tracks",
) {
    OutlinedTextField(
        value = query,
        onValueChange = { update(it.take(MAX_QUERY)) },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
    )
}

internal fun LibraryTrack.matchesDetail(query: String): Boolean {
    val term = query.trim()
    return term.isEmpty() ||
        listOfNotNull(title, artist, collection).any { it.contains(term, ignoreCase = true) } ||
        chapters.any { it.title.contains(term, ignoreCase = true) }
}
