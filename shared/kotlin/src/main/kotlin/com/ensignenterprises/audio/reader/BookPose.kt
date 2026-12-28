@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The flat pieces a book is drawn from, back to front. */
internal enum class BookFace { BACK, TOP, BOTTOM, SPINE, PAGE, COVER, INSIDE }

/**
 * Where a book is, in screen units. ([x], [y]) is the middle of the cover's hinge, angles are in degrees, and
 * [hinge] is how far the cover is open. [lean] tips the book on the shelf.
 */
internal data class BookPose(
    val x: Float,
    val y: Float,
    val z: Float,
    val pitch: Float,
    val turn: Float,
    val scale: Float,
    val thickness: Float,
    val hinge: Float = 0f,
    val lean: Float = 0f,
) {
    fun toward(
        other: BookPose,
        part: Float,
    ): BookPose {
        fun mix(
            from: Float,
            to: Float,
        ) = from + (to - from) * part
        return BookPose(
            mix(x, other.x),
            mix(y, other.y),
            mix(z, other.z),
            mix(pitch, other.pitch),
            mix(turn, other.turn),
            mix(scale, other.scale),
            mix(thickness, other.thickness),
            mix(hinge, other.hinge),
            mix(lean, other.lean),
        )
    }
}

/** The place a book was taken from: its spine or, when it stood [faceOut], its cover. */
internal data class ShelfSpot(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val faceOut: Boolean,
    val lean: Float = 0f,
)

/** How a perspective drawing maps a flat piece onto the screen: x, y and depth rows, for (u, v, 1). */
internal class Projection(
    val rows: FloatArray,
) {
    /** False once the piece has turned its back, so its picture must not be drawn. */
    val facesReader: Boolean
        get() {
            val (a, b, c) = rows
            return a * (rows[4] * rows[8] - rows[5] * rows[7]) -
                b * (rows[3] * rows[8] - rows[5] * rows[6]) +
                c * (rows[3] * rows[7] - rows[4] * rows[6]) > 0
        }

    /** Whether the screen point ([x], [y]) is on this piece, for a picture of [width] by [height]. */
    fun covers(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
    ): Boolean {
        val corners = listOf(map(0f, 0f), map(width, 0f), map(width, height), map(0f, height))
        // Inside a piece that faces the reader, every edge has the point on the same side.
        return facesReader &&
            corners.indices.all { index ->
                val (fromX, fromY) = corners[index]
                val (toX, toY) = corners[(index + 1) % corners.size]
                (toX - fromX) * (y - fromY) - (toY - fromY) * (x - fromX) >= 0
            }
    }

    fun map(
        u: Float,
        v: Float,
    ): Pair<Float, Float> {
        val depth = rows[6] * u + rows[7] * v + rows[8]
        return (rows[0] * u + rows[1] * v + rows[2]) / depth to (rows[3] * u + rows[4] * v + rows[5]) / depth
    }
}

/** Takes a book from its place on the shelf to the middle of a screen of [width] by [height] and opens it. */
internal class BookStage(
    private val width: Float,
    private val height: Float,
    spot: ShelfSpot?,
    private val unit: Float = 1f,
) {
    private val size =
        minOf(
            if (width > 700 * unit) 1.35f else 1.03f,
            (width / unit - 24) / 2 / COVER_WIDTH,
            (height / unit - 190) / COVER_HEIGHT,
        ).coerceAtLeast(0.35f) * unit
    val coverWidth = COVER_WIDTH * size
    val coverHeight = COVER_HEIGHT * size
    val centerY = maxOf(height * 0.41f, coverHeight / 2 + 66 * unit)
    val thickness = 40 * size

    private val poses: List<BookPose>

    init {
        val middle = ShelfSpot(width / 2, centerY, coverWidth / 2, coverHeight / 2, faceOut = true)
        val from = spot ?: middle.copy(left = middle.left - middle.width / 2, top = centerY - middle.height / 2)
        val scale = from.height / coverHeight
        // A leaning book turns around its bottom left corner.
        val angle = from.lean.radians()
        val reach = if (from.faceOut) 0f else from.width
        val rest =
            BookPose(
                x = from.left + reach * cos(angle) + from.height / 2 * sin(angle),
                y = from.top + from.height + reach * sin(angle) - from.height / 2 * cos(angle),
                z = 0f,
                pitch = 0f,
                turn = if (from.faceOut) 0f else 90f,
                scale = scale,
                thickness = if (from.faceOut) thickness else from.width / scale,
                lean = from.lean,
            )
        val out =
            rest.copy(
                y = rest.y + (if (from.faceOut) -8 else 6) * unit,
                z = (if (from.faceOut) 120 else 170) * unit,
                pitch = if (from.faceOut) 6f else -7f,
                turn = if (from.faceOut) 0f else 84f,
                lean = 0f,
            )
        val closed = BookPose(width / 2 - coverWidth / 2 + 6 * unit, centerY, 0f, 3f, 24f, 1f, thickness)
        val open = closed.copy(x = width / 2, pitch = 7f, turn = 0f, hinge = OPEN_HINGE)
        poses = listOf(rest, out, closed, open)
    }

    /** [time] runs from 0 on the shelf to 1 lying open. */
    fun pose(time: Float): BookPose {
        val at = time.coerceIn(0f, 1f)
        val step = STEPS.indexOfLast { it <= at }.coerceAtMost(STEPS.size - 2)
        val part = (at - STEPS[step]) / (STEPS[step + 1] - STEPS[step])
        return poses[step].toward(poses[step + 1], ease(part))
    }

    fun pieceWidth(face: BookFace) = if (face == BookFace.SPINE) thickness else coverWidth

    fun pieceHeight(face: BookFace) = if (face == BookFace.TOP || face == BookFace.BOTTOM) thickness else coverHeight

    /** Whether the book is under the point ([x], [y]) right now. */
    fun holds(
        x: Float,
        y: Float,
        pose: BookPose,
    ): Boolean = BookFace.entries.any { project(it, pose).covers(x, y, pieceWidth(it), pieceHeight(it)) }

    /** Where [face] is drawn. Its picture is as large as [coverWidth], [coverHeight] and [thickness] say. */
    @Suppress("LongMethod")
    fun project(
        face: BookFace,
        pose: BookPose,
    ): Projection {
        val h = coverHeight
        val w = coverWidth
        val t = pose.thickness
        val squeeze = t / thickness
        val hinge = pose.hinge.radians()
        val along = cos(hinge)
        val up = sin(hinge)
        val inset = 4 * size
        // Each piece is a corner plus one step along its width and one down its height.
        val (corner, across, down) =
            when (face) {
                BookFace.BACK -> Triple(point(0f, -h / 2, -t), point(1f, 0f, 0f), point(0f, 1f, 0f))
                BookFace.TOP ->
                    Triple(point(0f, inset - h / 2, -t), point(1f - inset / w, 0f, 0f), point(0f, 0f, squeeze))
                BookFace.BOTTOM ->
                    Triple(point(0f, h / 2 - inset, 0f), point(1f - inset / w, 0f, 0f), point(0f, 0f, -squeeze))
                BookFace.SPINE -> Triple(point(0f, -h / 2, -t), point(0f, 0f, squeeze), point(0f, 1f, 0f))
                BookFace.PAGE ->
                    Triple(
                        point(0f, inset - h / 2, -size),
                        point(1f - inset / w, 0f, 0f),
                        point(0f, 1f - 2 * inset / h, 0f),
                    )
                BookFace.COVER -> Triple(point(0f, -h / 2, 0f), point(along, 0f, up), point(0f, 1f, 0f))
                BookFace.INSIDE ->
                    Triple(point(w * along, -h / 2, w * up), point(-along, 0f, -up), point(0f, 1f, 0f))
            }
        val a = pose.rotate(corner)
        val b = pose.rotate(across)
        val c = pose.rotate(down)
        val eyeX = width / 2
        val eyeY = height * 0.4f
        val distance = 1500 * unit
        val depth = floatArrayOf(-b[2] / distance, -c[2] / distance, 1 - (a[2] + pose.z) / distance)
        return Projection(
            floatArrayOf(
                b[0] + eyeX * depth[0],
                c[0] + eyeX * depth[1],
                a[0] + pose.x - eyeX + eyeX * depth[2],
                b[1] + eyeY * depth[0],
                c[1] + eyeY * depth[1],
                a[1] + pose.y - eyeY + eyeY * depth[2],
                depth[0],
                depth[1],
                depth[2],
            ),
        )
    }

    private fun point(
        x: Float,
        y: Float,
        z: Float,
    ) = floatArrayOf(x, y, z)

    private fun BookPose.rotate(point: FloatArray): FloatArray {
        val turned = turn.radians()
        val x = (point[0] * cos(turned) + point[2] * sin(turned)) * scale
        val z = (point[2] * cos(turned) - point[0] * sin(turned)) * scale
        val y = point[1] * scale
        val tilted = pitch.radians()
        val y2 = y * cos(tilted) - z * sin(tilted)
        val z2 = y * sin(tilted) + z * cos(tilted)
        val tipped = lean.radians()
        return floatArrayOf(x * cos(tipped) - y2 * sin(tipped), x * sin(tipped) + y2 * cos(tipped), z2)
    }

    companion object {
        const val COVER_WIDTH = 170f
        const val COVER_HEIGHT = 262f
        const val OPEN_MILLIS = 2240
        const val CLOSE_MILLIS = 1080
        private const val OPEN_HINGE = 174f

        /** On the shelf, pulled out, turned to the reader, open. */
        private val STEPS = listOf(0f, 0.21f, 0.55f, 1f)
    }
}

private fun Float.radians() = (this * PI / 180).toFloat()

/** Starts quickly and settles slowly, like a hand. */
private fun ease(part: Float): Float {
    val rest = 1 - part
    return part * part * (3 - 2 * part) * rest + (1 - rest * rest * rest) * part
}
