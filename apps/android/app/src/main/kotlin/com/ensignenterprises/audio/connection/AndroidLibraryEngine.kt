package com.ensignenterprises.audio.connection

import android.content.Context
import com.ensignenterprises.audio.api.models.LANConnection
import com.ensignenterprises.audio.embedded.Embedded
import com.ensignenterprises.audio.embedded.Engine
import java.io.File
import java.io.IOException

/** Everything the library inside this app keeps, in no-backup storage. */
internal fun onDeviceLibraryFolder(context: Context) = File(context.noBackupFilesDir, "on-device-library")

/**
 * The Go library engine in server/embedded, bound through gomobile into the
 * same native library as the tunnel. Its files stay in no-backup storage.
 */
internal class AndroidLibraryEngine(
    context: Context,
) : LocalEngine {
    private val library = LibraryFolder(onDeviceLibraryFolder(context))
    private var engine: Engine? = null

    @Synchronized
    @Suppress("TooGenericExceptionCaught") // gomobile reports Go errors as Exception
    override fun open(): LANConnection {
        val running =
            engine ?: try {
                Embedded.open(library.folder.absolutePath, PLAYABLE)
            } catch (error: Exception) {
                throw IOException("Could not open the on-device library", error)
            }
        engine = running
        return LANConnection(running.address(), running.pin(), running.credential())
    }

    @Synchronized
    @Suppress("TooGenericExceptionCaught")
    override fun close() {
        val running = engine ?: return
        engine = null
        try {
            running.close()
        } catch (error: Exception) {
            throw IOException("Could not close the on-device library", error)
        }
    }

    @Synchronized
    override fun deleteLibrary() {
        close()
        library.delete()
    }

    override fun sweep() = library.sweep()

    private companion object {
        /** The container:codec pairs every supported Android version plays through Media3. */
        val PLAYABLE =
            listOf(
                "mp3:mp3",
                "mp4:aac",
                "mov:aac",
                "aac:aac",
                "flac:flac",
                "mp4:flac",
                "ogg:vorbis",
                "ogg:opus",
                "mp4:opus",
                "wav:pcm_u8",
                "wav:pcm_s16le",
                "wav:pcm_s24le",
                "wav:pcm_f32le",
            ).joinToString(",")
    }
}
