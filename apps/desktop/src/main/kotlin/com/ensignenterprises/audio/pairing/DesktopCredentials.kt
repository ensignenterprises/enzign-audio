package com.ensignenterprises.audio.pairing

import com.ensignenterprises.audio.connection.PairingRecord
import com.ensignenterprises.audio.connection.decodePairingRecord
import com.ensignenterprises.audio.connection.encode
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.nio.file.Files
import java.nio.file.Path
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

internal class DesktopCredentials : CredentialStore {
    private val file by lazy { Path.of(System.getenv("LOCALAPPDATA"), "Enzign Audio", "home.dat") }

    override fun read(): PairingRecord? {
        val text = if (Platform.isWindows()) {
            if (!Files.exists(file)) return null
            Crypt32Util.cryptUnprotectData(Files.readAllBytes(file)).decodeToString()
        } else {
            secret("lookup").ifEmpty { return null }
        }
        return decodeHomeRecord(text)
    }

    override fun write(record: PairingRecord) {
        val text = record.encode()
        if (Platform.isWindows()) {
            Files.createDirectories(file.parent)
            val temp = Files.createTempFile(file.parent, "home", ".tmp")
            try {
                Files.write(temp, Crypt32Util.cryptProtectData(text.encodeToByteArray()))
                Files.move(temp, file, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        } else {
            secret("store", text)
        }
    }

    override fun clear() {
        if (Platform.isWindows()) Files.deleteIfExists(file) else secret("clear")
    }

    // Send the record on stdin only. No plaintext file, command line or log.
    private fun secret(action: String, record: String? = null): String {
        val args = mutableListOf(secretTool(System.getenv("PATH")), action)
        if (record != null) args.add("--label=Enzign Audio")
        args.addAll(listOf("application", "com.ensignenterprises.audio", "account", "home"))
        val process = ProcessBuilder(args).start()
        try {
            process.outputStream.use { if (record != null) it.write(record.encodeToByteArray()) }
            check(process.waitFor(45, TimeUnit.SECONDS))
            if (action == "lookup" && process.exitValue() == 1 && process.errorStream.read() == -1) return ""
            check(process.exitValue() == 0)
            return process.inputStream.bufferedReader().use { it.readText().trim() }
        } finally {
            process.destroyForcibly()
        }
    }
}
