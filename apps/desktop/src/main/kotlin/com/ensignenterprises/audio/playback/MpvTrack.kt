package com.ensignenterprises.audio.playback

import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.ptr.DoubleByReference
import com.sun.jna.ptr.IntByReference
import java.io.Closeable
import java.lang.ref.Reference

/** Each track owns one handle until destruction, including all its callback references. */
internal class MpvTrack(
    private val stream: MediaStream,
    silent: Boolean = false,
    options: MpvStart = MpvStart(),
) : Closeable {
    private val api = LibMpv.api
    private val handle = requireNotNull(api.mpv_create())
    private val buffer = ByteArray(64 * 1024)
    private val callbacks = listOf(
        LibMpv.Read { _, dest, count ->
            stream.transfer {
                val read = stream.read(buffer, minOf(count, buffer.size.toLong()).toInt())
                if (read > 0) dest.write(0, buffer, 0, read)
                read.toLong()
            }
        },
        LibMpv.Seek { _, offset -> stream.transfer { stream.seek(offset) } },
        LibMpv.Size { stream.transfer { stream.size() } },
        LibMpv.Finish { stream.close() },
        LibMpv.Finish { stream.cancel() },
    )
    private val open = LibMpv.Open { _, _, info ->
        // mpv_stream_cb_info starts with a null cookie, then read/seek/size/close/cancel.
        callbacks.forEachIndexed { index, callback ->
            info.setPointer((index + 1L) * Native.POINTER_SIZE, CallbackReference.getFunctionPointer(callback))
        }
        0
    }

    init {
        try {
            fun option(key: String, value: String) {
                check(api.mpv_set_option_string(handle, key, value) >= 0) { "Unsupported mpv option $key" }
            }
            option("config", "no")
            option("video", "no")
            option("audio-display", "no")
            option("cache", "yes")
            option("cache-secs", "120")
            option("demuxer-max-bytes", "96MiB")
            option("cache-pause-wait", "2")
            option("demuxer", "lavf")
            option("demuxer-lavf-o", "protocol_whitelist=enzign")
            option("start", (options.position / 1000.0).toString())
            option("pause", if (options.paused) "yes" else "no")
            option("speed", options.speed.toString())
            option("volume", mpvVolume(options.gain).toString())
            if (silent) option("ao", "null")
            check(api.mpv_initialize(handle) >= 0)
            check(api.mpv_stream_cb_add_ro(handle, "enzign", null, open) >= 0)
            check(api.mpv_command(handle, arrayOf("loadfile", "enzign://audio", null)) >= 0)
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun pause(paused: Boolean) {
        check(api.mpv_set_property_string(handle, "pause", if (paused) "yes" else "no") >= 0)
    }

    fun speed(speed: Float) {
        check(api.mpv_set_property_string(handle, "speed", speed.toString()) >= 0)
    }

    fun seek(ms: Long) {
        check(api.mpv_command(handle, arrayOf("seek", (ms / 1000.0).toString(), "absolute+exact", null)) >= 0)
    }

    private var seeking = false
    private var seeks = 0L

    fun poll(): MpvProgress {
        while (true) {
            val event = api.mpv_wait_event(handle, 0.0)
            when (event.getInt(0)) {
                0 -> break
                20 -> seeking = true // MPV_EVENT_SEEK
                21 -> if (seeking) { // MPV_EVENT_PLAYBACK_RESTART
                    seeking = false
                    seeks++
                }
                // mpv_event.data on x86-64 points to mpv_event_end_file, first field is reason.
                7 -> {
                    stream.checkFailure()
                    check(event.getPointer(16).getInt(0) == 0)
                    return MpvProgress(ended = true)
                }
            }
        }
        val seconds = DoubleByReference()
        val ready = api.mpv_get_property(handle, "time-pos", 5, seconds) >= 0
        val ahead = DoubleByReference()
        api.mpv_get_property(handle, "demuxer-cache-duration", 5, ahead)
        val buffering = IntByReference()
        api.mpv_get_property(handle, "paused-for-cache", 3, buffering)
        return MpvProgress(
            (seconds.value * 1000).toLong().coerceAtLeast(0),
            ready,
            seeks = seeks,
            aheadMs = (ahead.value * 1000).toLong().coerceAtLeast(0),
            buffering = buffering.value != 0,
        )
    }

    override fun close() {
        stream.cancel()
        api.mpv_terminate_destroy(handle)
        stream.close()
        Reference.reachabilityFence(this)
    }
}

internal data class MpvStart(
    val position: Long = 0,
    val paused: Boolean = false,
    val speed: Float = 1f,
    val gain: Float = 1f,
)

/** mpv's volume scales amplitude by (volume / 100)^3, so take the cube root of a linear gain. */
internal fun mpvVolume(gain: Float): Double = Math.cbrt(gain.toDouble()) * 100
