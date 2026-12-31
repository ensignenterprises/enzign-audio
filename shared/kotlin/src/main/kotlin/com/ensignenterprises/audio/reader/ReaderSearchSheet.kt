@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReaderSearchSheet(
    search: ReaderSearching,
    onClose: () -> Unit,
    onFind: (ReaderFind) -> Unit,
) {
    LaunchedEffect(search.query) { search.search() }
    SearchSheet(onClose) {
        SearchField(search.query, "Search this book") { search.query = it }
        val finds = search.finds
        when {
            finds == null -> if (search.query.isNotBlank()) Searching()
            finds.finds.isEmpty() -> NothingFound()
            else -> FindList(search, finds, onFind)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchSheet(
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ReaderColors.Surface,
        contentColor = ReaderColors.Ivory,
    ) { Column(Modifier.fillMaxHeight(0.85f).imePadding(), content = content) }
}

@Composable
internal fun Searching() {
    Middle { CircularProgressIndicator(color = ReaderColors.Muted) }
}

@Composable
internal fun NothingFound() {
    Middle { Icon(ReaderIcons.Search, "Nothing found", Modifier.size(48.dp), tint = ReaderColors.Line) }
}

@Composable
internal fun SearchField(
    query: String,
    label: String,
    onQuery: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    OutlinedTextField(
        query,
        { onQuery(it.take(MAX_QUERY)) },
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .focusRequester(focus)
            .semantics { contentDescription = label },
        leadingIcon = { Icon(ReaderIcons.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = {
                    onQuery("")
                    focus.requestFocus()
                }) { Icon(Icons.Default.Close, contentDescription = "Clear") }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedTextColor = ReaderColors.Ivory,
                unfocusedTextColor = ReaderColors.Ivory,
                cursorColor = ReaderColors.Ivory,
                focusedBorderColor = ReaderColors.Ivory,
                unfocusedBorderColor = ReaderColors.Muted,
                focusedLeadingIconColor = ReaderColors.Muted,
                unfocusedLeadingIconColor = ReaderColors.Muted,
                focusedTrailingIconColor = ReaderColors.Muted,
                unfocusedTrailingIconColor = ReaderColors.Muted,
            ),
    )
}

@Composable
private fun FindList(
    search: ReaderSearching,
    finds: ReaderFinds,
    onFind: (ReaderFind) -> Unit,
) {
    val count = finds.finds.size
    Text(
        if (finds.exact) "# $count" else "≈ $count",
        Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics {
            contentDescription = if (finds.exact) "$count found" else "$count close matches"
            liveRegion = LiveRegionMode.Polite
        },
        color = ReaderColors.Muted,
        fontSize = 14.sp,
    )
    LazyColumn(state = search.list) {
        items(finds.finds) {
            val passage = remember(it) { search.document.passage(it) }
            PassageRow(passage) { if (search.current) onFind(it) }
        }
    }
}

/** A find with what a list shows of it. */
internal data class ReaderPassage(
    val find: ReaderFind,
    val snippet: ReaderSnippet,
    val chapter: String,
    val percent: Int,
)

internal fun ReaderDocument.passage(find: ReaderFind): ReaderPassage {
    val at = words.positionOf(find.word)
    return ReaderPassage(find, words.snippet(find), chapters[at.chapter].title, at.percent)
}

@Composable
internal fun PassageRow(
    passage: ReaderPassage,
    onClick: () -> Unit,
) {
    val text =
        remember(passage) {
            val snippet = passage.snippet
            buildAnnotatedString {
                append(snippet.text)
                val style = SpanStyle(color = ReaderColors.Ivory, fontWeight = FontWeight.Bold)
                addStyle(style, snippet.match.first, snippet.match.last + 1)
            }
        }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text,
                color = ReaderColors.Muted,
                fontFamily = FontFamily.Serif,
                fontSize = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                passage.chapter,
                color = ReaderColors.Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text("${passage.percent}%", color = ReaderColors.Muted, fontSize = 14.sp)
    }
}

@Composable
private fun Middle(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

private const val MAX_QUERY = 300
