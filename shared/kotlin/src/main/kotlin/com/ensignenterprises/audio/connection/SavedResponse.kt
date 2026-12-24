package com.ensignenterprises.audio.connection

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection.HTTP_OK

/**
 * An answer on this device: when it was last known to be current, and for how
 * long that lasts. The tag is empty if the server can't tell whether it changed.
 */
internal class SavedResponse(
    val url: String,
    val tag: String,
    val type: String,
    val checkedAt: Long,
    val freshMillis: Long,
    val body: ByteArray,
) {
    // A clock that was set back must not keep an answer for longer.
    fun fresh(now: Long) = now in checkedAt until checkedAt + freshMillis

    fun current(now: Long) = SavedResponse(url, tag, type, now, freshMillis, body)

    fun answer(request: Request): Response =
        Response
            .Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(HTTP_OK)
            .message("Saved")
            .header("Content-Type", type)
            .body(body.toResponseBody(type.toMediaTypeOrNull()))
            .build()

    fun write(file: File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(FORMAT)
            out.writeUTF(url)
            out.writeUTF(tag)
            out.writeUTF(type)
            out.writeLong(checkedAt)
            out.writeLong(freshMillis)
            out.writeInt(body.size)
            out.write(body)
        }
    }

    companion object {
        private const val FORMAT = 1

        /** Null for a file from another version of the app. */
        fun read(file: File): SavedResponse? =
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != FORMAT) return null
                val url = input.readUTF()
                val tag = input.readUTF()
                val type = input.readUTF()
                val checkedAt = input.readLong()
                val freshMillis = input.readLong()
                val size = input.readInt()
                if (size !in 0..file.length()) throw IOException("Damaged saved answer")
                SavedResponse(url, tag, type, checkedAt, freshMillis, ByteArray(size).also(input::readFully))
            }
    }
}
