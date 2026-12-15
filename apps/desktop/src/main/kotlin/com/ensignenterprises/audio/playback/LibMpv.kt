package com.ensignenterprises.audio.playback

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.DoubleByReference
import java.io.File

internal interface LibMpv : Library {
    fun mpv_create(): Pointer?
    fun mpv_set_option_string(handle: Pointer, name: String, value: String): Int
    fun mpv_initialize(handle: Pointer): Int
    fun mpv_stream_cb_add_ro(handle: Pointer, protocol: String, data: Pointer?, open: Open): Int
    fun mpv_command(handle: Pointer, args: Array<String?>): Int
    fun mpv_set_property_string(handle: Pointer, name: String, value: String): Int
    fun mpv_get_property(handle: Pointer, name: String, format: Int, value: DoubleByReference): Int
    fun mpv_wait_event(handle: Pointer, timeout: Double): Pointer
    fun mpv_terminate_destroy(handle: Pointer)

    fun interface Open : Callback { fun invoke(data: Pointer?, uri: String, info: Pointer): Int }
    fun interface Read : Callback { fun invoke(cookie: Pointer?, buffer: Pointer, count: Long): Long }
    fun interface Seek : Callback { fun invoke(cookie: Pointer?, position: Long): Long }
    fun interface Size : Callback { fun invoke(cookie: Pointer?): Long }
    fun interface Finish : Callback { fun invoke(cookie: Pointer?) }

    companion object {
        val api: LibMpv by lazy {
            val folder = File(System.getProperty("jpackage.app-path", ".")).parentFile
            val file = if (Platform.isWindows()) "app/libmpv_windows-x86_64.dll" else "../lib/app/libmpv_linux-x86_64.so"
            val path = System.getProperty("enzign.player") ?: File(folder, file).canonicalPath
            // mpv_create returns null unless LC_NUMERIC is "C", and the JVM sets the
            // locale from the environment at startup (en_US.UTF-8 and so on).
            if (Platform.isLinux()) Native.load("c", LibC::class.java).setlocale(LC_NUMERIC_LINUX, "C")
            Native.load(path, LibMpv::class.java)
        }
    }
}

private const val LC_NUMERIC_LINUX = 1

private interface LibC : Library {
    fun setlocale(category: Int, locale: String): Pointer?
}
