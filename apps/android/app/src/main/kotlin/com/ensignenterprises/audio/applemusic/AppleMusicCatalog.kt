package com.ensignenterprises.audio.applemusic

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import com.ensignenterprises.audio.R

/** Keep terms in memory only. Editing or leaving the page cancels the previous result. */
@Composable
internal fun AppleMusicCatalog(
    library: AppleMusicLibrary,
    artwork: ImageLoader,
    play: (AppleMusicItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf<String?>(null) }
    var answer by remember { mutableStateOf<AppleMusicLoad?>(null) }
    val focus = LocalFocusManager.current
    val submit = {
        if (query.isNotBlank()) {
            focus.clearFocus()
            submitted = query.trim()
        }
    }
    LaunchedEffect(submitted) {
        val term = submitted ?: return@LaunchedEffect
        val page = library.search(term)
        if (submitted == term) {
            answer = page
            submitted = null
        }
    }
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                submitted = null
                answer = null
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            label = { Text(stringResource(R.string.apple_music_catalog_search)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            trailingIcon = {
                TextButton(onClick = submit, enabled = query.isNotBlank() && submitted == null) {
                    Text(stringResource(R.string.apple_music_search_action))
                }
            },
        )
        if (submitted != null) {
            CircularProgressIndicator()
        } else {
            CatalogResults(answer, artwork, play)
        }
    }
}

@Composable
private fun CatalogResults(
    page: AppleMusicLoad?,
    artwork: ImageLoader,
    play: (AppleMusicItem) -> Unit,
) {
    when (page) {
        null -> Text(stringResource(R.string.apple_music_catalog_hint), Modifier.padding(horizontal = 20.dp))
        is AppleMusicLoad.Failed -> Text(stringResource(page.problem.message))
        is AppleMusicLoad.Loaded ->
            if (page.items.isEmpty()) {
                Text(stringResource(R.string.apple_music_no_matches))
            } else {
                LazyColumn {
                    items(page.items, key = { it.id }) { song -> AppleMusicRow(song, artwork) { play(song) } }
                }
            }
    }
}
