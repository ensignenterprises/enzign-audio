package com.ensignenterprises.audio.connection

import com.ensignenterprises.audio.api.infrastructure.Serializer
import com.ensignenterprises.audio.platform.desktopDataDirectory
import com.ensignenterprises.audio.api.models.LANConnection
import com.sun.jna.Platform
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Everything the library inside this app keeps. */
internal fun onDeviceLibraryFolder(): Path = desktopDataDirectory().resolve("on-device-library")

/**
 * Runs server/cmd/enzign-engine, the on-device library for desktop. The engine
 * prints its connection once and ends when its input closes, so it can't
 * outlive the app even after a crash. libmpv plays every format it imports.
 */
internal class DesktopLibraryEngine(
    private val folder: Path,
    private val program: File = packagedEngine(),
) : LocalEngine {
    private val library = LibraryFolder(folder.toFile())
    private var process: Process? = null
    private var connection: LANConnection? = null

    val available get() = program.isFile

    @Synchronized
    override fun open(): LANConnection {
        connection?.takeIf { process?.isAlive == true }?.let { return it }
        Files.createDirectories(folder)
        val started = ProcessBuilder(program.path, "-data-dir", folder.toAbsolutePath().toString())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        process = started
        // A stuck start must not block the app forever.
        val watchdog = thread(isDaemon = true) {
            try {
                Thread.sleep(START_TIMEOUT_MILLIS)
                started.destroyForcibly()
            } catch (_: InterruptedException) {
                // The engine answered in time.
            }
        }
        val line = try {
            started.inputReader().readLine()
        } finally {
            watchdog.interrupt()
        }
        val opened = line?.let { Serializer.moshi.adapter(LANConnection::class.java).fromJson(it) }
        if (opened == null) {
            close()
            throw IOException("Could not open the on-device library")
        }
        connection = opened
        return opened
    }

    @Synchronized
    override fun close() {
        val running = process ?: return
        process = null
        connection = null
        try {
            running.outputStream.close()
        } catch (_: IOException) {
            // It already ended.
        }
        if (!running.waitFor(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) running.destroyForcibly().waitFor()
    }

    @Synchronized
    override fun deleteLibrary() {
        close()
        library.delete()
    }

    override fun sweep() = library.sweep()

    private companion object {
        const val START_TIMEOUT_MILLIS = 30_000L
        const val STOP_TIMEOUT_SECONDS = 10L
    }
}

private fun packagedEngine(): File {
    System.getProperty("enzign.engine")?.let { return File(it) }
    val folder = File(System.getProperty("jpackage.app-path", ".")).parentFile
    return File(folder, if (Platform.isWindows()) "app/enzign-engine.exe" else "../lib/app/enzign-engine").canonicalFile
}
