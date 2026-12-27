@file:Suppress("MagicNumber", "TooManyFunctions")

package com.ensignenterprises.audio.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ensignenterprises.audio.platform.BackHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** A book taken off the shelf. [document] is null while it loads; the book opens meanwhile. */
@Composable
@Suppress("LongMethod", "LongParameterList")
internal fun ReaderBookPreview(
    book: ReaderBook,
    document: ReaderDocument?,
    pull: BookPull,
    onRead: (Boolean) -> Unit,
    onClose: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var opening by remember { mutableStateOf<Job?>(null) }
    val closed by rememberUpdatedState(onClose)
    val putBack = {
        if (!closing) {
            closing = true
            opening?.cancel()
            scope.launch {
                pull.putBack()
                closed()
            }
        }
    }
    LaunchedEffect(Unit) { opening = scope.launch { pull.open() } }
    BackHandler(onBack = putBack)

    val entry = remember(book) { readerSpine(book) }
    val open = !closing && pull.time == 1f
    val controls by animateFloatAsState(if (open) 1f else 0f)
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(Unit) { detectTapGestures { putBack() } },
    ) {
        val density = LocalDensity.current.density
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        val stage =
            remember(width, height, density, origin) {
                val spot = pull.spot?.let { it.copy(left = it.left - origin.x, top = it.top - origin.y) }
                BookStage(width, height, spot, density)
            }
        HeldBook(entry, document, stage) { stage.pose(pull.time) }
        // The open book itself doesn't close when tapped.
        val left = width / 2 - stage.coverWidth
        val top = stage.centerY - stage.coverHeight / 2
        Box(
            Modifier
                .size((stage.coverWidth * 2 / density).dp, (stage.coverHeight / density).dp)
                .offset((left / density).dp, (top / density).dp)
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { contentDescription = describe(entry, document) },
        )
        Row(
            Modifier.fillMaxWidth().padding(14.dp).graphicsLayer { alpha = controls },
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            RoundButton(Icons.AutoMirrored.Filled.ArrowBack, "Back to shelf", !closing, putBack)
            if (onRemove != null) RoundButton(Icons.Default.Delete, "Remove book", open) { confirmRemove = true }
        }
        PreviewActions(
            book,
            open && document != null,
            onRead,
            Modifier
                .align(Alignment.TopCenter)
                .offset(y = ((stage.centerY + stage.coverHeight / 2) / density + 34).dp)
                .graphicsLayer { alpha = controls },
        )
    }
    if (confirmRemove && onRemove != null) RemoveBookDialog(book, { confirmRemove = false }, onRemove)
}

private fun describe(
    entry: ReaderSpine,
    document: ReaderDocument?,
): String =
    listOfNotNull(
        entry.book.title,
        document?.author,
        document?.let { "${it.chapters.size} chapters" },
        if (entry.book.lastOpened > 0) "${entry.book.position.percent}% read" else null,
    ).joinToString(", ")

/** Draws every side of the book that faces the reader. [pose] is read while drawing, so moving it is cheap. */
@Composable
internal fun HeldBook(
    entry: ReaderSpine,
    document: ReaderDocument?,
    stage: BookStage,
    pose: () -> BookPose,
) {
    val pictures = LocalShelfPictures.current
    val measurer = rememberTextMeasurer(32)
    val art = remember(pictures, measurer) { BookArt(pictures, measurer) }
    val pages = remember(pictures, measurer) { PageArt(pictures, measurer) }
    Box(Modifier.fillMaxSize()) {
        Spacer(Modifier.fillMaxSize().drawBehind { shadow(stage, pose()) })
        BookFace.entries.forEach { face ->
            val size = stage.faceSize(face)
            Face(size, { stage.project(face, pose()) }) {
                with(art) {
                    when (face) {
                        BookFace.BACK -> back(entry)
                        BookFace.TOP, BookFace.BOTTOM -> with(pages) { pageEdges() }
                        BookFace.SPINE -> spine(entry)
                        BookFace.PAGE -> with(pages) { page(entry, document) }
                        BookFace.COVER -> cover(entry)
                        BookFace.INSIDE -> inside(entry)
                    }
                }
            }
            if (face == BookFace.PAGE) {
                // The ribbon hangs out below the pages.
                val ribbon = Size(stage.coverWidth * 0.048f, stage.coverHeight * 0.13f)
                Face(ribbon, {
                    stage.project(BookFace.PAGE, pose()).shifted(stage.coverWidth * 0.58f, stage.coverHeight * 0.965f)
                }) { with(pages) { ribbon() } }
            }
        }
    }
}

private fun BookStage.faceSize(face: BookFace): Size =
    when (face) {
        BookFace.TOP, BookFace.BOTTOM -> Size(coverWidth, thickness)
        BookFace.SPINE -> Size(thickness, coverHeight)
        else -> Size(coverWidth, coverHeight)
    }

private fun Projection.shifted(
    u: Float,
    v: Float,
): Projection {
    val moved = rows.copyOf()
    listOf(0, 3, 6).forEach { row -> moved[row + 2] += rows[row] * u + rows[row + 1] * v }
    return Projection(moved)
}

@Composable
private fun Face(
    size: Size,
    place: () -> Projection,
    draw: DrawScope.() -> Unit,
) {
    val matrix = remember { Matrix() }
    Spacer(
        Modifier
            .drawWithContent {
                val projection = place()
                if (projection.facesReader) {
                    matrix.set(projection)
                    drawIntoCanvas {
                        it.save()
                        it.concat(matrix)
                        drawContent()
                        it.restore()
                    }
                }
            }.layout { measurable, _ ->
                // The projection starts from the stage's corner, whatever the size of the piece.
                val piece = measurable.measure(Constraints.fixed(size.width.roundToInt(), size.height.roundToInt()))
                layout(0, 0) { piece.place(0, 0) }
            }.graphicsLayer()
            .drawBehind(draw),
    )
}

/** Compose multiplies row vectors, so each column here is one of the projection's rows. */
private fun Matrix.set(projection: Projection) {
    val rows = projection.rows
    reset()
    listOf(0, 1, 3).forEachIndexed { row, column ->
        this[0, column] = rows[row * 3]
        this[1, column] = rows[row * 3 + 1]
        this[3, column] = rows[row * 3 + 2]
    }
}

private fun DrawScope.shadow(
    stage: BookStage,
    pose: BookPose,
) {
    val open = pose.hinge / 174f
    val width = stage.coverWidth * (1.3f + 0.9f * open)
    val center = Offset(size.width / 2, stage.centerY + stage.coverHeight * 0.53f)
    val strength = (1 - kotlin.math.abs(pose.y - stage.centerY) / size.height).coerceIn(0f, 1f) * 0.8f
    drawContext.canvas.save()
    drawContext.canvas.translate(center.x, center.y)
    drawContext.canvas.scale(1f, 0.16f)
    val soft = Brush.radialGradient(listOf(shade(strength), Color.Transparent), Offset.Zero, width / 2)
    drawCircle(soft, width / 2, Offset.Zero)
    drawContext.canvas.restore()
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors =
            IconButtonDefaults.iconButtonColors(
                containerColor = ReaderColors.Surface.copy(alpha = 0.85f),
                contentColor = ReaderColors.Ivory,
                disabledContainerColor = ReaderColors.Surface.copy(alpha = 0.85f),
            ),
        modifier = Modifier.size(48.dp),
        shape = CircleShape,
    ) { Icon(icon, label) }
}

@Composable
private fun PreviewActions(
    book: ReaderBook,
    enabled: Boolean,
    onRead: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = { onRead(true) },
            enabled = enabled,
            shape = shape,
            colors = ButtonDefaults.buttonColors(ReaderColors.Accent, Color(0xFF1A1208)),
        ) {
            Icon(Icons.Default.PlayArrow, null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (book.position.percent == 100) "Listen again" else "Listen", fontSize = 16.sp)
        }
        OutlinedButton(
            onClick = { onRead(false) },
            enabled = enabled,
            shape = shape,
            colors =
                ButtonDefaults.outlinedButtonColors(
                    containerColor = ReaderColors.Surface.copy(alpha = 0.9f),
                    contentColor = ReaderColors.Ivory,
                    disabledContainerColor = ReaderColors.Surface.copy(alpha = 0.9f),
                ),
        ) {
            Icon(ReaderIcons.Book, null, Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text("Read", fontSize = 16.sp)
        }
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
