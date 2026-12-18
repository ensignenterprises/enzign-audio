@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
@Suppress("LongParameterList")
internal fun ReaderShelf(
    books: List<ReaderBook>?,
    busy: Boolean,
    onOpen: (Long) -> Unit,
    onListen: (Long) -> Unit,
    onImport: () -> Unit,
    onRetry: () -> Unit,
    onShared: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
            Text("Reader", Modifier.weight(1f), fontFamily = FontFamily.Serif, fontSize = 32.sp)
            if (onShared != null) TextButton(onClick = onShared) { Text("Shared", color = ReaderColors.Accent) }
            IconButton(onClick = onImport, enabled = !busy) {
                Icon(Icons.Default.Add, contentDescription = "Import a book file", tint = ReaderColors.Accent)
            }
        }
        when {
            books == null && busy ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            books == null ->
                TextButton(onClick = onRetry, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Try again")
                }
            books.isEmpty() -> EmptyShelf(onImport, busy)
            else -> Bookshelves(books, onOpen, onListen)
        }
    }
}

@Composable
private fun EmptyShelf(
    onImport: () -> Unit,
    busy: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp)) {
        Text("Your bookshelf", fontFamily = FontFamily.Serif, fontSize = 24.sp)
        Spacer(Modifier.height(12.dp))
        Text("Choose a TXT, EPUB or text-based PDF to start reading.", color = ReaderColors.Muted)
        TextButton(onClick = onImport, enabled = !busy) { Text("Import a book", color = ReaderColors.Accent) }
        Spacer(Modifier.height(24.dp))
        WoodenShelf(Modifier.fillMaxWidth().height(13.dp))
    }
}

@Composable
internal fun Bookshelves(
    books: List<ReaderBook>,
    onOpen: (Long) -> Unit,
    onListen: (Long) -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val recent =
        remember(books) {
            recentReading(books)
        }
    val groups = remember(books) { readerShelves(books) }
    LazyColumn(
        contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        if (recent.isNotEmpty()) {
            item("continue-listening") {
                val latest = recent.first()
                Button(
                    onClick = { onListen(latest.id) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                ) {
                    Column {
                        Text("Continue listening", fontSize = 18.sp)
                        Text(latest.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            item("continue-reading") { ContinueShelf(recent, onOpen) }
        }
        items(groups, key = { "shelf-" + it.key }) { shelf ->
            SpineShelf(shelf, onOpen)
        }
        if (footer != null) item("more-books") { footer() }
    }
}

@Composable
private fun ContinueShelf(
    books: List<ReaderBook>,
    onOpen: (Long) -> Unit,
) {
    Column {
        ShelfHeading("Continue reading")
        LazyRow(
            contentPadding = PaddingValues(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(books, key = ReaderBook::id) { book ->
                Column(
                    Modifier
                        .width(126.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .clickable(role = Role.Button) { onOpen(book.id) },
                ) {
                    BookCover(
                        book.title,
                        binding(book.title),
                        true,
                        Modifier
                            .fillMaxWidth()
                            .height(174.dp)
                            .rotate(if (coverHash(book.title) % 2u == 0u) -2f else 2f),
                    )
                    Text(
                        book.title,
                        Modifier.padding(top = 10.dp),
                        color = ReaderColors.Ivory,
                        fontFamily = FontFamily.Serif,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(top = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LinearProgressIndicator(
                            progress = { book.position.percent / 100f },
                            modifier = Modifier.weight(1f).height(2.dp).clearAndSetSemantics { },
                            color = ReaderColors.Accent,
                            trackColor = ReaderColors.Line,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                        Text("${book.position.percent}%", color = ReaderColors.Muted, fontSize = 12.sp)
                    }
                }
            }
        }
        WoodenShelf(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(13.dp))
    }
}

@Composable
private fun SpineShelf(
    shelf: ReaderShelfGroup,
    onOpen: (Long) -> Unit,
) {
    Column {
        ShelfHeading(shelf.title)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val available = maxWidth.value - 16
            val rows =
                remember(shelf, available) {
                    val wrapped = mutableListOf<List<ReaderSpine>>()
                    var row = mutableListOf<ReaderSpine>()
                    var used = 0
                    for (entry in shelf.books) {
                        val width = spineWidth(entry.book) + 3
                        if (row.isNotEmpty() && used + width > available) {
                            wrapped += row
                            row = mutableListOf()
                            used = 0
                        }
                        row += entry
                        used += width
                    }
                    if (row.isNotEmpty()) wrapped += row
                    wrapped
                }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            row.forEach { entry ->
                                val bindingName = if (entry.volume == null) entry.book.title else shelf.key
                                Spine(entry, binding(bindingName)) { onOpen(entry.book.id) }
                            }
                        }
                        WoodenShelf(Modifier.fillMaxWidth().height(13.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfHeading(title: String) {
    Text(
        title,
        Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp),
        fontFamily = FontFamily.Serif,
        fontSize = 24.sp,
        lineHeight = 27.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Spine(
    entry: ReaderSpine,
    binding: ReaderBinding,
    onOpen: () -> Unit,
) {
    val height = spineHeight(entry.book)
    val shape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)
    Box(
        Modifier
            .width(spineWidth(entry.book).dp)
            .height(height.dp)
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(binding.shadow, binding.cloth, binding.shadow)))
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = entry.book.title },
        contentAlignment = Alignment.Center,
    ) {
        val band =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .height(1.dp)
                .background(binding.foil.copy(alpha = 0.52f))
        Box(Modifier.align(Alignment.TopCenter).padding(top = 11.dp).then(band))
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 11.dp).then(band))
        if (binding.style == ReaderCoverStyle.BANDS || binding.style == ReaderCoverStyle.LEATHER) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 24.dp).then(band))
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).then(band))
        }
        if (entry.book.lastOpened > 0L) BookRibbon(Modifier.align(Alignment.TopEnd).padding(end = 3.dp))
        Text(
            text = entry.volume?.let { "Volume $it" } ?: entry.book.title,
            modifier =
                Modifier
                    .padding(vertical = 17.dp, horizontal = 4.dp)
                    .clearAndSetSemantics { }
                    .verticalSpineText(),
            color = binding.foil,
            fontFamily = FontFamily.Serif,
            fontSize = 14.sp,
            lineHeight = 14.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.verticalSpineText(): Modifier =
    layout { measurable, constraints ->
        val textConstraints = Constraints(maxWidth = constraints.maxHeight, maxHeight = constraints.maxWidth)
        val placeable = measurable.measure(textConstraints)
        layout(placeable.height, placeable.width) {
            val center = (placeable.width - placeable.height) / 2
            placeable.placeWithLayer(-center, center) {
                rotationZ = -90f
            }
        }
    }
