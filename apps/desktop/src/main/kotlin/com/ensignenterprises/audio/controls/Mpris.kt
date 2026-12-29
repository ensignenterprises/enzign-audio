package com.ensignenterprises.audio.controls

import com.ensignenterprises.audio.playback.NowPlaying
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

internal class Mpris(private val controls: DesktopMediaControls) : MprisRoot, MprisPlayer, Properties {
    private val current get() = controls.state.value
    override fun getObjectPath() = PATH
    override fun Raise() = Unit
    override fun Quit() = Unit
    override fun Next() = controls.send(MediaCommand.NEXT)
    override fun Previous() = controls.send(MediaCommand.PREVIOUS)
    override fun PlayPause() = controls.send(MediaCommand.TOGGLE)
    override fun Pause() = controls.send(MediaCommand.PAUSE)
    override fun Play() = controls.send(MediaCommand.PLAY)
    override fun Stop() = controls.send(MediaCommand.STOP)
    override fun Seek(offset: Long) = controls.seekLibrary {
        val state = state.value
        seek(state.progress.position + offset / 1000, state.track?.id)
    }

    override fun SetPosition(track: DBusPath, position: Long) = controls.seekLibrary {
        val state = state.value
        if (sameTrack(track, trackId(state)) && position >= 0) seek(position / 1000, state.track?.id)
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

    private fun libraryPlayback(state: NowPlaying): Map<String, Variant<*>> = mapOf(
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

    private fun readerPlayback(reading: ReadingMedia): Map<String, Variant<*>> {
        val fields = mutableMapOf<String, Variant<*>>(
            "mpris:trackid" to Variant(DBusPath("$PATH/reading/" + reading.key.encodeToByteArray().toHexString())),
            "xesam:title" to Variant(reading.title),
        )
        reading.chapter?.let { fields["xesam:album"] = Variant(it) }
        return mapOf(
            "PlaybackStatus" to Variant(if (reading.playing) "Playing" else "Paused"),
            "Metadata" to Variant(fields, "a{sv}"),
            "CanGoNext" to Variant(true),
            "CanGoPrevious" to Variant(true),
            "CanPlay" to Variant(true),
            "CanPause" to Variant(true),
            "CanSeek" to Variant(false),
            "CanControl" to Variant(true),
            "Rate" to Variant(reading.speed.toDouble()),
            "MinimumRate" to Variant(0.5),
            "MaximumRate" to Variant(3.0),
        )
    }

    fun playback(state: DesktopMediaState): Map<String, Variant<*>> =
        state.reading?.let(::readerPlayback) ?: libraryPlayback(state.library)

    override fun GetAll(name: String): Map<String, Variant<*>> = when (name) {
        ROOT -> mapOf(
            "Identity" to Variant("Enzign Archive"),
            "CanRaise" to Variant(false),
            "CanQuit" to Variant(false),
            "HasTrackList" to Variant(false),
            "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
            "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
        )
        PLAYER -> {
            val state = current
            val position = if (state.reading == null) state.library.progress.position else 0L
            playback(state) + ("Position" to Variant(position * 1000))
        }
        else -> emptyMap()
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(name: String, key: String): A = GetAll(name).getValue(key) as A
    override fun <A> Set(name: String, key: String, value: A) = throw UnsupportedOperationException()
}

internal suspend fun serveMpris(controls: DesktopMediaControls) {
    DBusConnectionBuilder.forSessionBus().withShared(false).build().use { bus ->
        val service = Mpris(controls)
        bus.exportObject(PATH, service)
        bus.requestBusName("$ROOT.EnzignAudio")
        var last: DesktopMediaState? = null
        var seeks = 0L
        controls.state.collect { state ->
            val library = state.library
            if (state.reading == null && library.progress.seeks > seeks) {
                bus.sendMessage(MprisPlayer.Seeked(PATH, library.progress.position * 1000))
            }
            seeks = library.progress.seeks
            val status = if (state.reading != null) {
                DesktopMediaState(reading = state.reading)
            } else {
                state.copy(library = library.copy(progress = library.progress.copy(position = 0)))
            }
            if (last != status) {
                bus.sendMessage(Properties.PropertiesChanged(PATH, PLAYER, service.playback(state), emptyList()))
                last = status
            }
        }
    }
}
