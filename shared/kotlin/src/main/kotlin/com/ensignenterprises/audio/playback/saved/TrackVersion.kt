package com.ensignenterprises.audio.playback.saved

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/** What the server said about a file. Bytes from two versions must never be mixed. */
internal data class TrackVersion(
    val tag: String,
    val length: Long,
    val type: String,
) {
    /** Whether this is a smaller copy of a lossless file, which only plays away from home. */
    val smaller get() = tag.startsWith("\"high-")

    /** How long piece [number] is when it is whole. */
    fun pieceLength(number: Long): Long = minOf(TrackPieces.PIECE.toLong(), length - number * TrackPieces.PIECE)

    fun write(file: File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeUTF(tag)
            out.writeLong(length)
            out.writeUTF(type)
        }
    }

    companion object {
        fun read(file: File): TrackVersion? =
            try {
                DataInputStream(file.inputStream().buffered()).use { input ->
                    TrackVersion(input.readUTF(), input.readLong(), input.readUTF()).takeIf { it.length > 0 }
                }
            } catch (_: IOException) {
                null
            }
    }
}
