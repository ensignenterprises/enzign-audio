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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.platform.OnFindKey

private const val LEAN = -6.5f
private val CaseWidth = 1000.dp

@Composable
@Suppress("LongParameterList")
internal fun ReaderShelf(
    books: List<ReaderBook>?,
    busy: Boolean,
    pull: BookPull,
    onOpen: (Long) -> Unit,
    onListen: (Long) -> Unit,
    onImport: () -> Unit,
    onRetry: () -> Unit,
    onShared: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    onSearch: () -> Unit = {},
) {
    OnFindKey(onSearch)
    Column(Modifier.fillMaxSize().bookcase(LocalShelfPictures.current)) {
        BookcaseCrown("Reader", onBack) {
            // Without a server and any book there is nothing to search.
            if (onShared != null || !books.isNullOrEmpty()) SearchAllButton(onSearch)
            if (onShared != null) {
                IconButton(onClick = onShared) { Icon(ReaderIcons.People, "Shared books", tint = Gilt) }
            }
            IconButton(onClick = onImport, enabled = !busy) {
                Icon(Icons.Default.Add, "Import a book file", tint = Gilt)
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
            else -> Bookshelves(books, pull, onOpen, onListen)
        }
    }
}

@Composable
internal fun SearchAllButton(onSearch: () -> Unit) {
    IconButton(onClick = onSearch) { Icon(ReaderIcons.Search, "Search all books", tint = Gilt) }
}

@Composable
private fun EmptyShelf(
    onImport: () -> Unit,
    busy: Boolean,
) {
    BookcaseBay {
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Choose a TXT, EPUB or text-based PDF to start reading.", color = ReaderColors.Ivory)
            TextButton(onClick = onImport, enabled = !busy) { Text("Import a book", color = ReaderColors.Accent) }
        }
    }
    BookcaseBoard()
}

@Composable
internal fun Bookshelves(
    books: List<ReaderBook>,
    pull: BookPull,
    onOpen: (Long) -> Unit,
    onListen: (Long) -> Unit,
    footer: (@Composable () -> Unit)? = null,
) {
    val recent = remember(books) { recentReading(books).map { readerSpine(it) } }
    val groups = remember(books) { readerShelves(books) }
    val pictures = LocalShelfPictures.current
    val measurer = rememberTextMeasurer(96)
    val art = remember(pictures, measurer) { BookArt(pictures, measurer) }
    val shelf = remember(art, pull, onOpen) { ShelfDrawing(art, PageArt(pictures, measurer), pull, onOpen) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val caseWidth = minOf(maxWidth, CaseWidth)
        val inside = caseWidth - PostWidth * 2 - 10.dp
        val rows = remember(groups, inside) { groups.associate { it.key to shelfRows(it.books, inside.value) } }
        LazyColumn(Modifier.widthIn(max = caseWidth), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (recent.isNotEmpty()) {
                item("continue-listening") { ListenBar(recent.first()) { onListen(recent.first().book.id) } }
                item("continue-reading") {
                    BookcaseBoard()
                    BookcaseBay {
                        LazyRow(
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(17.dp),
                        ) {
                            items(recent, key = { it.book.id }) { FaceOut(it, shelf) }
                        }
                    }
                    BookcaseBoard("Continue reading")
                }
            }
            groups.forEach { group ->
                val shelves = rows.getValue(group.key)
                itemsIndexed(shelves, key = { index, _ -> "shelf-${group.key}-$index" }) { index, row ->
                    BookcaseBay { SpineRow(row, index == shelves.lastIndex && lastBookLeans(row, inside.value), shelf) }
                    BookcaseBoard(group.title, repeated = index > 0)
                }
            }
            if (footer != null) item("more-books") { footer() }
        }
    }
}

/** What every book on the shelves needs to draw itself and to be taken out. */
private class ShelfDrawing(
    val art: BookArt,
    val pages: PageArt,
    val pull: BookPull,
    val open: (Long) -> Unit,
)

@Composable
private fun ListenBar(
    entry: ReaderSpine,
    onListen: () -> Unit,
) {
    val percent = entry.book.position.percent
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 12.dp)
            .leatherBar(LocalShelfPictures.current)
            .clickable(role = Role.Button, onClickLabel = "Continue listening", onClick = onListen)
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(42.dp).background(ReaderColors.Accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.PlayArrow, "Continue listening", tint = Color(0xFF1A1208))
        }
        Text(
            entry.book.title,
            Modifier.weight(1f),
            color = ReaderColors.Ivory,
            fontFamily = FontFamily.Serif,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text("$percent%", Modifier.padding(end = 5.dp), color = Color(0xFFD8CBB6), fontSize = 14.sp)
    }
}

/** Takes the book from exactly where it is drawn. */
@Composable
private fun Modifier.takesOut(
    entry: ReaderSpine,
    shelf: ShelfDrawing,
    faceOut: Boolean,
    lean: Float = 0f,
): Modifier {
    val seen = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val place = ShelfPlace(entry.book.id, faceOut)
    return onGloballyPositioned {
        seen[0] = it
        shelf.pull.laidOut(place) { shelf.pull.find(it, faceOut, lean) }
    }.graphicsLayer {
        alpha = if (shelf.pull.place == place) 0f else 1f
        rotationZ = lean
        transformOrigin = TransformOrigin(0f, 1f)
    }.clickable(role = Role.Button) {
        val spot = seen[0]?.let { shelf.pull.find(it, faceOut, lean) }
        shelf.pull.take(place, spot)
        shelf.open(entry.book.id)
    }.semantics {
        contentDescription =
            if (faceOut) "${entry.book.title}, ${entry.book.position.percent}% read" else entry.book.title
    }
}

@Composable
private fun FaceOut(
    entry: ReaderSpine,
    shelf: ShelfDrawing,
) {
    val gone = shelf.pull.place == ShelfPlace(entry.book.id, true)
    Box(Modifier.padding(top = 24.dp).height(150.dp).width(98.dp)) {
        Spacer(
            Modifier
                .align(Alignment.TopEnd)
                .offset((-14).dp, if (entry.volume == null) (-22).dp else (-34).dp)
                .size(31.dp, 54.dp)
                .alpha(if (gone) 0f else 1f)
                .picture { with(shelf.pages) { slip(entry) } },
        )
        CastShadow(Modifier.align(Alignment.BottomCenter), 98.dp)
        Spacer(
            Modifier
                .fillMaxSize()
                .takesOut(entry, shelf, faceOut = true)
                .clip(RoundedCornerShape(2.dp, 5.dp, 5.dp, 2.dp))
                .picture { with(shelf.art) { cover(entry) } },
        )
    }
}

/** A soft shadow on the shelf in front of a book. */
@Composable
private fun CastShadow(
    modifier: Modifier,
    width: Dp,
) {
    Spacer(
        modifier.width(width).height(9.dp).offset(3.dp, 6.dp).drawBehind {
            drawRect(Brush.verticalGradient(listOf(shade(0.75f), shade(0f))))
        },
    )
}

@Composable
private fun SpineRow(
    row: List<ReaderSpine>,
    leans: Boolean,
    shelf: ShelfDrawing,
) {
    Row(
        Modifier.fillMaxSize().padding(start = 5.dp, end = 5.dp, bottom = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        row.forEachIndexed { index, entry ->
            val lean = if (leans && index == row.lastIndex) LEAN else 0f
            if (lean != 0f) Spacer(Modifier.width(20.dp))
            Spacer(
                Modifier
                    .size(spineWidth(entry).dp, spineHeight(entry).dp)
                    .takesOut(entry, shelf, faceOut = false, lean = lean)
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp, bottomStart = 1.dp, bottomEnd = 1.dp))
                    .picture { with(shelf.art) { spine(entry) } },
            )
        }
    }
}

/** Loads the pictures once for the shelf and the book taken from it. */
@Composable
internal fun WithShelfPictures(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalShelfPictures provides rememberShelfPictures(), content = content)
}
