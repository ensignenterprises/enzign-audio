@file:Suppress("MagicNumber", "LongParameterList")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReaderTopBar(
    title: String,
    bookmarked: Boolean,
    canBookmark: Boolean,
    onClose: () -> Unit,
    onSearch: () -> Unit,
    onContents: () -> Unit,
    onAppearance: () -> Unit,
    onBookmark: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to shelf")
        }
        Text(
            title,
            Modifier.weight(1f).padding(horizontal = 4.dp),
            fontFamily = FontFamily.Serif,
            fontSize = 21.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onSearch) {
            Icon(ReaderIcons.Search, contentDescription = "Search this book")
        }
        IconButton(onClick = onContents) {
            Icon(ReaderIcons.Chapters, contentDescription = "Bookmarks and chapters")
        }
        IconButton(
            onClick = onAppearance,
            modifier = Modifier.semantics { contentDescription = "Reading appearance" },
        ) {
            Text("Aa", fontFamily = FontFamily.Serif, fontSize = 20.sp)
        }
        IconToggleButton(checked = bookmarked, onCheckedChange = { onBookmark() }, enabled = canBookmark) {
            Icon(
                if (bookmarked) ReaderIcons.BookmarkOn else ReaderIcons.Bookmark,
                contentDescription = "Bookmark",
                tint = ReaderColors.Ivory,
            )
        }
    }
    HorizontalDivider(color = ReaderColors.Line)
}
