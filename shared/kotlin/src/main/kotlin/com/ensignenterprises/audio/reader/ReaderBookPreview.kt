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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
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
import kotlin.coroutines.coroutineContext

@Composable
internal fun ReaderBookPreview(
    document: ReaderDocument,
    onRead: (Boolean) -> Unit,
    onClose: () -> Unit,
    onRemove: (() -> Unit)? = null,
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
    LaunchedEffect(Unit) {
        if (coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            hinge.snapTo(177f)
        } else {
            hinge.animateTo(177f, tween(540, easing = FastOutSlowInEasing))
        }
    }
    BackHandler(onBack = close)
    val book = document.book
    val action = rememberUpdatedState(onRemove)
    Column(Modifier.fillMaxSize()) {
        ReaderToolbar(book.title, close) {
            if (onRemove != null) {
                IconButton(onClick = { confirmRemove = true }, enabled = !closing) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove book", tint = ReaderColors.Muted)
                }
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
            OpenBook(book, document.author, document.chapters.size, hinge.value)
            PreviewActions(book, !closing && !hinge.isRunning, onRead)
        }
    }
    if (confirmRemove) action.value?.let { RemoveBookDialog(book, { confirmRemove = false }, it) }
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
    author: String?,
    chapterCount: Int,
    angle: Float,
) {
    val binding = binding(book.title)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, 460.dp)
        Row(Modifier.width(width)) {
            Spacer(Modifier.width(width / 2))
            TitleLeaf(book, author, chapterCount, binding, Modifier.width(width / 2).aspectRatio(0.71f))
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
                        .aspectRatio(0.71f)
                        .graphicsLayer {
                            cameraDistance = size.width * 4f
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            rotationY = -angle
                            translationX = size.width * (1f - angle / 177f) * 0.24f
                            translationY = size.height * (1f - angle / 177f) * 0.15f
                        }.graphicsLayer {
                            rotationY = if (angle > 90f) 180f else 0f
                        },
            )
        }
    }
}

@Composable
private fun TitleLeaf(
    book: ReaderBook,
    author: String?,
    chapterCount: Int,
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
                book.title,
                color = ReaderColors.Ink,
                fontFamily = FontFamily.Serif,
                fontSize = 21.sp,
                lineHeight = 24.sp,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (author != null) {
                Text(
                    author,
                    color = ReaderColors.Ink,
                    fontFamily = FontFamily.Serif,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text("$chapterCount chapters", color = ReaderColors.Ink, fontSize = 14.sp)
            if (book.lastOpened > 0) Text("${book.position.percent}% read", color = ReaderColors.Ink, fontSize = 14.sp)
        }
    }
}

@Composable
private fun PreviewActions(
    book: ReaderBook,
    enabled: Boolean,
    onRead: (Boolean) -> Unit,
) {
    Button(
        onClick = { onRead(true) },
        enabled = enabled,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = ReaderColors.Ivory,
                contentColor = ReaderColors.Ink,
            ),
    ) {
        Text(
            when {
                book.position.percent == 100 -> "Listen again"
                book.lastOpened == 0L -> "Listen"
                else -> "Continue listening"
            },
        )
    }
    TextButton(onClick = { onRead(false) }, enabled = enabled) {
        Text(if (book.lastOpened == 0L) "Start reading" else "Continue reading", color = ReaderColors.Accent)
    }
}
