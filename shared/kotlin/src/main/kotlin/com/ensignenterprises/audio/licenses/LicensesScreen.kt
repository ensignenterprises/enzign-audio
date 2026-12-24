package com.ensignenterprises.audio.licenses

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ensignenterprises.audio.platform.LocalAppFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** The open-source software in this app; each row opens its license text. */
@Composable
internal fun LicensesScreen(open: (key: String, title: String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                "Enzign Archive is open source under the Apache License 2.0. It includes the software credited here.",
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(LicenseDocument.entries) { document ->
            Text(
                document.title,
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { open(document.key, document.title) }
                    .padding(20.dp),
            )
        }
    }
}

/** One license text, a paragraph per row, because some run to thousands of lines. */
@Composable
internal fun LicenseText(name: String) {
    val files = LocalAppFiles.current
    val paragraphs by produceState(emptyList<String>(), name) {
        value =
            withContext(Dispatchers.IO) {
                try {
                    val file = LicenseDocument.valueOf(name).file
                    licenseParagraphs(files(file).use { it.readBytes().decodeToString() })
                } catch (_: IOException) {
                    listOf("This text is missing from the app. Find it at github.com/ensignenterprises/enzign-audio.")
                }
            }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(paragraphs) {
            Text(
                it,
                Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
