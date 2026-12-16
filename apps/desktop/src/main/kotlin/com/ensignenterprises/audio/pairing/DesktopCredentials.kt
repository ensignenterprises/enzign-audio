package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.decodePairingRecord
import com.ensignenterprises.audio.connection.encode
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit

// Never search the current directory for a tool that receives credentials.
internal fun secretTool(path: String?): String =
    path.orEmpty().splitToSequence(':')
        .map { Path.of(it) }
        .filter { it.isAbsolute }
        .map { it.resolve("secret-tool") }
        .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
        ?.toString() ?: "/usr/bin/secret-tool"

/**
 * Desktop pairs at home only, so a saved record with a tailcat side is
 * unreadable here; the user can forget it and pair again.
 */
internal fun decodeHomeRecord(text: String): PairingRecord =
    decodePairingRecord(text).also { require(it.remote == null && it.lan != null) { "Not a home pairing" } }

internal class DesktopCredentials(
    private val directory: Path = credentialDirectory(),
) : CredentialStore {
    private val indexFile = directory.resolve("saved-pairings.json")

    override fun readIndex(): PairingIndex? =
        if (Files.exists(indexFile)) decodeIndex(Files.readString(indexFile)) else null

    override fun writeIndex(index: PairingIndex) =
        save(indexFile, index.encodeIndex().encodeToByteArray())

    override fun read(id: String): PairingRecord? {
        val text = if (Platform.isWindows()) {
            val file = directory.resolve("$id.dat")
            if (!Files.exists(file)) return null
            Crypt32Util.cryptUnprotectData(Files.readAllBytes(file)).decodeToString()
        } else {
            secret("lookup", id).ifEmpty { return null }
        }
        return decodeHomeRecord(text)
    }

    override fun write(id: String, record: PairingRecord) {
        val text = record.encode()
        if (Platform.isWindows()) {
            save(directory.resolve("$id.dat"), Crypt32Util.cryptProtectData(text.encodeToByteArray()))
        } else {
            secret("store", id, text)
        }
    }

    override fun clear(id: String) {
        if (Platform.isWindows()) Files.deleteIfExists(directory.resolve("$id.dat")) else secret("clear", id)
    }

    private fun save(file: Path, bytes: ByteArray) {
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
        try {
            Files.write(temp, bytes)
            Files.move(temp, file, REPLACE_EXISTING, ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    // Send the record on stdin only. No plaintext file, command line or log.
    private fun secret(action: String, id: String, record: String? = null): String {
        val args = mutableListOf(secretTool(System.getenv("PATH")), action)
        if (record != null) args.add("--label=Enzign Audio")
        args.addAll(listOf("application", "com.ensignenterprises.audio", "account", id))
        val process = ProcessBuilder(args).start()
        try {
            process.outputStream.use { if (record != null) it.write(record.encodeToByteArray()) }
            check(process.waitFor(45, TimeUnit.SECONDS))
            if (action in listOf("lookup", "clear") && process.exitValue() == 1 && process.errorStream.read() == -1) return ""
            check(process.exitValue() == 0)
            return process.inputStream.bufferedReader().use { it.readText().trim() }
        } finally {
            process.destroyForcibly()
        }
    }
}


private fun credentialDirectory(): Path =
    if (Platform.isWindows()) {
        Path.of(System.getenv("LOCALAPPDATA"), "Enzign Audio")
    } else {
        val state = System.getenv("XDG_STATE_HOME")?.let(Path::of)?.takeIf { it.isAbsolute }
            ?: Path.of(System.getProperty("user.home"), ".local", "state")
        state.resolve("enzign-audio")
    }
