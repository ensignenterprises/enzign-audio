@file:Suppress("MagicNumber")

package com.ensignenterprises.audio.reader.voices

import com.ensignenterprises.audio.reader.kokoro.KokoroVoice
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** 510 style rows of 256 little-endian floats, the same layout as a bundled voice. */
internal const val VOICE_PACK_BYTES = 510 * 256 * Float.SIZE_BYTES
internal const val MAX_VOICE_NAME = 40

internal data class CustomVoice(
    val id: String,
    val name: String,
)

/**
 * Each voice is one file holding its name and its generated pack, so saving and removing
 * are atomic. [directory] must be private to the app and outside backups. No audio is kept.
 */
internal class CustomVoiceStore(
    private val directory: Path,
) {
    @Synchronized
    fun list(): List<CustomVoice> =
        files("*$SUFFIX")
            .mapNotNull { file ->
                val id = file.fileName.toString().removeSuffix(SUFFIX)
                if (KokoroVoice.isCustom(id)) readName(file)?.let { CustomVoice(id, it) } else null
            }.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))

    @Synchronized
    fun save(
        name: String,
        pack: ByteArray,
    ): CustomVoice {
        val label = voiceName(name)
        if (label.isEmpty()) throw VoiceProblem("Give this voice a name.")
        voicePack(pack)
        if (list().any { it.name.equals(label, ignoreCase = true) }) {
            throw VoiceProblem("You already have a voice with that name.")
        }
        Files.createDirectories(directory)
        files("*$PENDING").forEach(Files::deleteIfExists)
        val voice = CustomVoice(KokoroVoice.newCustomId(), label)
        val pending = Files.createTempFile(directory, "voice", PENDING)
        try {
            DataOutputStream(Files.newOutputStream(pending).buffered()).use { output ->
                val encoded = label.toByteArray()
                output.writeInt(FORMAT)
                output.writeShort(encoded.size)
                output.write(encoded)
                output.write(pack)
            }
            Files.move(pending, file(voice.id), ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(pending)
        }
        return voice
    }

    @Synchronized
    fun pack(id: String): ByteBuffer {
        val file = file(id)
        if (readName(file) == null) throw IOException("Voice unavailable")
        val bytes = Files.readAllBytes(file)
        return voicePack(bytes.copyOfRange(bytes.size - VOICE_PACK_BYTES, bytes.size))
    }

    @Synchronized
    fun remove(id: String) {
        Files.deleteIfExists(file(id))
    }

    private fun file(id: String): Path {
        // Saved choices supply this, so never let one name a path.
        require(KokoroVoice.isCustom(id))
        return directory.resolve("$id$SUFFIX")
    }

    private fun files(pattern: String): List<Path> =
        if (Files.isDirectory(directory)) {
            Files.newDirectoryStream(directory, pattern).use { it.toList() }
        } else {
            emptyList()
        }

    /** Returns null for a file this app didn't finish writing, so a damaged voice is never offered. */
    private fun readName(file: Path): String? =
        try {
            DataInputStream(Files.newInputStream(file).buffered()).use { input ->
                val known = input.readInt() == FORMAT
                val length = input.readUnsignedShort()
                val whole = Files.size(file) == HEADER_BYTES + length + VOICE_PACK_BYTES
                if (known && whole) ByteArray(length).also(input::readFully).decodeToString() else null
            }
        } catch (_: IOException) {
            null
        }

    private companion object {
        const val SUFFIX = ".voice"
        const val PENDING = ".pending"
        const val FORMAT = 0x455A5631
        const val HEADER_BYTES = 6L
    }
}

internal fun voiceName(typed: String): String =
    typed
        .filterNot(Char::isISOControl)
        .trim()
        .take(MAX_VOICE_NAME)
        .trim()

internal fun voicePack(bytes: ByteArray): ByteBuffer {
    val pack = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val whole = bytes.size == VOICE_PACK_BYTES
    if (!whole || !(0 until bytes.size step Float.SIZE_BYTES).all { pack.getFloat(it).isFinite() }) {
        throw IOException("Invalid voice pack")
    }
    return pack
}
