@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.platform.BackHandler
import kotlinx.coroutines.launch

@Composable
internal fun ReaderBookPreview(
    document: ReaderDocument,
    onRead: () -> Unit,
    onClose: () -> Unit,
    onRemove: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hinge = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    val close = {
        if (!closing) {
            closing = true
            scope.launch {
                hinge.animateTo(0f, tween(250, easing = FastOutSlowInEasing))
                onClose()
            }
        }
    }
    LaunchedEffect(Unit) { hinge.animateTo(177f, tween(540, easing = FastOutSlowInEasing)) }
    BackHandler(onBack = close)
    val book = document.book
    val chapter = document.chapters[book.position.chapter.coerceIn(document.chapters.indices)]
    Column(Modifier.fillMaxSize()) {
        ReaderToolbar(book.title, close) {
            IconButton(onClick = { confirmRemove = true }, enabled = !closing) {
                Icon(Icons.Default.Delete, contentDescription = "Remove book", tint = ReaderColors.Muted)
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            OpenBook(book, chapter, hinge.value)
            Button(
                onClick = onRead,
                enabled = !closing && !hinge.isRunning,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = ReaderColors.Ivory,
                        contentColor = ReaderColors.Ink,
                    ),
            ) {
                Text(if (book.lastOpened == 0L) "Start reading" else "Continue reading")
            }
        }
    }
    if (confirmRemove) {
        RemoveBookDialog(book, { confirmRemove = false }, onRemove)
    }
}

@Composable
private fun RemoveBookDialog(
    book: ReaderBook,
    dismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text("Remove book?") },
        text = {
            Text("Remove “${book.title}” and its saved place from the Reader? The original file stays.")
        },
        confirmButton = {
            TextButton(onClick = {
                dismiss()
                onRemove()
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { dismiss() }) { Text("Cancel") } },
    )
}

@Composable
private fun OpenBook(
    book: ReaderBook,
    chapter: ReaderChapter,
    angle: Float,
) {
    val binding = binding(book.title)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, 460.dp)
        Row(Modifier.width(width)) {
            Spacer(Modifier.width(width / 2))
            ChapterLeaf(chapter, binding, Modifier.width(width / 2).aspectRatio(0.64f))
        }
        Row(Modifier.width(width).clearAndSetSemantics { }) {
            Spacer(Modifier.width(width / 2))
            BookCover(
                book.title,
                binding,
                bookmarked = book.lastOpened != 0L && angle < 90f,
                modifier =
                    Modifier
                        .width(width / 2)
                        .aspectRatio(0.64f)
                        .graphicsLayer {
                            cameraDistance = size.width * 4f
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            rotationY = -angle
                        }.graphicsLayer {
                            rotationY = if (angle > 90f) 180f else 0f
                        },
            )
        }
    }
}

@Composable
private fun ChapterLeaf(
    chapter: ReaderChapter,
    binding: ReaderBinding,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp)
    Box(
        modifier
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(binding.foil, ReaderColors.Paper, ReaderColors.Paper)))
            .border(3.dp, binding.cloth, shape),
    ) {
        BookRibbon(Modifier.align(Alignment.TopEnd).padding(end = 15.dp))
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                chapter.title,
                color = ReaderColors.Ink,
                fontFamily = FontFamily.Serif,
                fontSize = 21.sp,
                lineHeight = 24.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            chapter.blocks.firstOrNull(String::isNotBlank)?.let { excerpt ->
                Spacer(Modifier.height(12.dp))
                Text(
                    excerpt,
                    color = ReaderColors.Ink,
                    fontFamily = FontFamily.Serif,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
