package com.ensignenterprises.audio.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

internal class DesktopPreferences(private val file: Path) : ShelfPreferences {
    private var values = Properties().apply {
        if (Files.exists(file)) Files.newBufferedReader(file).use(::load)
    }

    private val revision = MutableStateFlow(0L)
    override val changes = revision.map { Unit }

    override val keys: Set<String> @Synchronized get() = values.stringPropertyNames()

    @Synchronized
    override fun <T> read(block: ShelfPreferences.() -> T): T = block()

    @Synchronized
    override fun getString(key: String, default: String?): String? = values.getProperty(key, default)

    override fun getBoolean(key: String, default: Boolean): Boolean = getString(key, null)?.toBooleanStrictOrNull() ?: default

    override fun getLong(key: String, default: Long): Long = getString(key, null)?.toLongOrNull() ?: default

    override fun getFloat(key: String, default: Float): Float = getString(key, null)?.toFloatOrNull() ?: default

    @Synchronized
    override fun update(vararg values: Pair<String, Any?>) {
        val next = Properties().apply { putAll(this@DesktopPreferences.values) }
        for ((key, value) in values) {
            if (value == null) next.remove(key) else next.setProperty(key, value.toString())
        }
        // A full or read-only disk must not stop the UI or playback; keep the values in memory.
        try {
            writePrivateFile(file) { temp -> Files.newBufferedWriter(temp).use { next.store(it, null) } }
        } catch (error: IOException) {
            log.log(System.Logger.Level.WARNING, "Could not save preferences", error)
        }
        this.values = next
        revision.value++
    }
}

private val log = System.getLogger(DesktopPreferences::class.java.name)
