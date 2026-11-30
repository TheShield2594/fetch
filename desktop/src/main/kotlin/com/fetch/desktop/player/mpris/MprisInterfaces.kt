@file:Suppress("FunctionName", "LocalVariableName")

package com.fetch.desktop.player.mpris

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal

// The MPRIS2 interfaces Fetch exports (#762), as dbus-java maps them: the member names are the
// D-Bus ones, so they start with a capital. https://specifications.freedesktop.org/mpris-spec/latest/

/** `org.mpris.MediaPlayer2`: the player as an application. */
@DBusInterfaceName(MprisModel.ROOT_INTERFACE)
interface MediaPlayer2 : DBusInterface {
    fun Raise()
    fun Quit()
}

/** `org.mpris.MediaPlayer2.Player`: transport controls; the properties go through `org.freedesktop.DBus.Properties`. */
@DBusInterfaceName(MprisModel.PLAYER_INTERFACE)
interface MediaPlayer2Player : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    /** [Offset] in microseconds, either way. */
    fun Seek(Offset: Long)
    fun SetPosition(TrackId: DBusPath, Position: Long)
    fun OpenUri(Uri: String)

    /** The position jumped (a seek, not playing on): the new one in microseconds. */
    class Seeked(path: String, Position: Long) : DBusSignal(path, Position)
}
