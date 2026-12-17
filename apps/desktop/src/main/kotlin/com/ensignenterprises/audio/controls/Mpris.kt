package com.ensignenterprises.audio.controls

import com.ensignenterprises.audio.playback.NowPlaying
import com.ensignenterprises.audio.playback.DesktopPlaybackEngine
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import org.freedesktop.dbus.messages.DBusSignal

private const val ROOT = "org.mpris.MediaPlayer2"
private const val PLAYER = "$ROOT.Player"
private const val PATH = "/org/mpris/MediaPlayer2"

@DBusInterfaceName(ROOT)
interface MprisRoot : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName(PLAYER)
interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(offset: Long)
    fun SetPosition(track: DBusPath, position: Long)

    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

internal fun sameTrack(remote: DBusPath, local: DBusPath) = remote.path == local.path

internal class Mpris(private val queue: DesktopPlaybackEngine) : MprisRoot, MprisPlayer, Properties {
    private val current get() = queue.state.value
    override fun getObjectPath() = PATH
    override fun Raise() = Unit
    override fun Quit() = Unit
    override fun Next() = queue.seekToNextMediaItem()
    override fun Previous() = queue.seekToPreviousMediaItem()
    override fun PlayPause() = queue.togglePlayback()
    override fun Pause() = queue.toggle(true)
    override fun Play() = queue.toggle(false)
    override fun Stop() = queue.stop()
    override fun Seek(offset: Long) = queue.seek(current.progress.position + offset / 1000)
    override fun SetPosition(track: DBusPath, position: Long) {
        val state = current
        if (sameTrack(track, trackId(state)) && position >= 0) queue.seek(position / 1000, state.track?.id)
    }

    private fun trackId(state: NowPlaying) = DBusPath("$PATH/track/${state.track?.id?.encodeToByteArray()?.toHexString() ?: "none"}")

    private fun metadata(state: NowPlaying): Variant<*> {
        val fields = mutableMapOf<String, Variant<*>>()
        state.track?.let {
            fields["mpris:trackid"] = Variant(trackId(state))
            fields["mpris:length"] = Variant(it.durationMs * 1000)
            fields["xesam:title"] = Variant(it.title)
            fields["xesam:artist"] = Variant(listOf(it.artist.orEmpty()), "as")
        }
        return Variant(fields, "a{sv}")
    }

    fun playback(state: NowPlaying): Map<String, Variant<*>> = mapOf(
        "PlaybackStatus" to Variant(if (!state.active) "Stopped" else if (state.paused) "Paused" else "Playing"),
        "Metadata" to metadata(state),
        "CanGoNext" to Variant(state.hasNext),
        "CanGoPrevious" to Variant(state.hasPrevious),
        "CanPlay" to Variant(state.track != null),
        "CanPause" to Variant(state.active),
        "CanSeek" to Variant(state.progress.ready),
        "CanControl" to Variant(true),
        "Rate" to Variant(state.speed.toDouble()),
        "MinimumRate" to Variant(1.0),
        "MaximumRate" to Variant(1.0),
    )

    override fun GetAll(name: String): Map<String, Variant<*>> = when (name) {
        ROOT -> mapOf(
            "Identity" to Variant("Enzign Audio"),
            "CanRaise" to Variant(false),
            "CanQuit" to Variant(false),
            "HasTrackList" to Variant(false),
            "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
            "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
        )
        PLAYER -> playback(current) + ("Position" to Variant(current.progress.position * 1000))
        else -> emptyMap()
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(name: String, key: String): A = GetAll(name).getValue(key) as A
    override fun <A> Set(name: String, key: String, value: A) = throw UnsupportedOperationException()
}

internal suspend fun serveMpris(queue: DesktopPlaybackEngine) {
    DBusConnectionBuilder.forSessionBus().withShared(false).build().use { bus ->
        val service = Mpris(queue)
        bus.exportObject(PATH, service)
        bus.requestBusName("$ROOT.EnzignAudio")
        var last: NowPlaying? = null
        queue.state.collect { state ->
            val status = state.copy(progress = state.progress.copy(position = 0))
            if (state.progress.seeks > (last?.progress?.seeks ?: 0)) {
                bus.sendMessage(MprisPlayer.Seeked(PATH, state.progress.position * 1000))
            }
            if (last != status) {
                bus.sendMessage(Properties.PropertiesChanged(PATH, PLAYER, service.playback(state), emptyList()))
                last = status
            }
        }
    }
}
