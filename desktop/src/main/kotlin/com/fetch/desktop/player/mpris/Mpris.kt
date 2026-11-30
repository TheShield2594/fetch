package com.fetch.desktop.player.mpris

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Fetch's MPRIS2 service (#762): `org.mpris.MediaPlayer2.fetch` on the session bus, so the
 * keyboard's media keys work while another window has focus, and the desktop's "now playing"
 * (GNOME's media controls, KDE's Media Player widget, `playerctl`) shows and drives what plays,
 * in the built-in player and in mpv's window alike. The Android TV app's media session
 * (`PlayerMediaSessionMetadata.kt`) is the model for what it shows.
 *
 * A playback [open]s a [Handle] with its [MprisControls], keeps it current with
 * [Handle.update], and [Handle.close]s it when it ends: the name is then released and the entry
 * goes. The newest handle wins; an older one closing afterwards changes nothing.
 *
 * It uses dbus-java (pure Java over the bus's Unix socket) rather than libdbus over JNA, as
 * [com.fetch.desktop.player.IdleInhibitor] does for one method call: exporting an object with
 * methods, properties and signals would need variants and dictionaries marshalled by hand, and
 * a mistake there would crash the app in native code rather than throw.
 *
 * Nothing here blocks the caller or throws: the bus work runs on a thread of its own, and
 * without a session bus (another OS, a bare session, a sandbox) it says so once on stderr and
 * does nothing until the next playback tries again.
 */
object Mpris {
    private val isLinux: Boolean = System.getProperty("os.name").orEmpty().lowercase().contains("linux")

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mpris").apply { isDaemon = true }
    }

    /** The newest playback's handle; null when nothing plays. */
    @Volatile private var current: Handle? = null

    // Written only on the worker thread.
    private var bus: Bus? = null
    /** The properties last sent, for PropertiesChanged. */
    private var published: Map<String, Any> = emptyMap()
    /** The position last read and when, for Seeked. */
    private var lastPositionSec: Double? = null
    private var lastPositionAtMs = 0L
    /** A Seek or SetPosition came over the bus: the next check reports Seeked (MPRIS asks for one). */
    private val askedSeek = AtomicReference<AskedSeek?>(null)

    /** Where a Seek or SetPosition over the bus is going, and when it was asked. */
    private class AskedSeek(val fromSec: Double?, val targetSec: Double, val atMs: Long)

    private fun askSeek(fromSec: Double?, targetSec: Double) {
        askedSeek.set(AskedSeek(fromSec, targetSec.coerceAtLeast(0.0), System.currentTimeMillis()))
    }
    /** The bus couldn't be reached for this playback: not tried again until the next [open]. */
    private var gaveUp = false
    private var reportedFailure = false

    /** One playback's entry in the desktop's "now playing". */
    class Handle internal constructor(internal val controls: MprisControls) {
        @Volatile internal var now: NowPlaying? = null
        private val pending = AtomicBoolean(false)

        /** What plays now; cheap to call often (calls are coalesced, and only changes are sent). */
        fun update(now: NowPlaying) {
            if (this.now == now) return
            this.now = now
            if (pending.compareAndSet(false, true)) onWorker {
                pending.set(false)
                publish(this)
            }
        }

        /** Playback ended: the entry goes, unless a newer playback has taken over. */
        fun close() = onWorker { if (current === this) clear() }
    }

    /** Starts the entry for a new playback, which replaces any earlier one. */
    fun open(controls: MprisControls): Handle {
        val handle = Handle(controls)
        // On the worker, so an earlier playback's close() can't clear this one after the check.
        onWorker {
            current = handle
            gaveUp = false
        }
        return handle
    }

    private fun onWorker(block: () -> Unit) {
        if (!isLinux) return
        try {
            worker.execute {
                try {
                    block()
                } catch (e: Throwable) {
                    report("MPRIS failed", e)
                }
            }
        } catch (_: Exception) {
            // The executor is gone (shutting down).
        }
    }

    init {
        if (isLinux) {
            // Seeked: a jump in the position (the seek bar, a key, Skip Intro) is noticed within a second.
            worker.scheduleWithFixedDelay({ runCatching { checkSeek() }.onFailure { report("MPRIS Seeked failed", it) } }, 1, 1, TimeUnit.SECONDS)
        }
    }

    // --- On the worker thread ---

    private fun publish(handle: Handle) {
        if (current !== handle) return
        val bus = connect() ?: return
        val now = handle.now
        val properties = MprisModel.playerProperties(now)
        val changed = MprisModel.changed(published, properties)
        published = properties
        if (changed.isNotEmpty()) {
            bus.signal(Properties.PropertiesChanged(MprisModel.OBJECT_PATH, MprisModel.PLAYER_INTERFACE, variants(changed), emptyList()))
        }
        // A new file starts its position afresh, without a Seeked.
        if (changed.containsKey("Metadata")) lastPositionSec = null
    }

    private fun checkSeek() {
        val handle = current ?: return
        val bus = bus ?: return
        val now = handle.now ?: return
        val position = handle.controls.positionSec().takeIf { it.isFinite() } ?: return
        val at = System.currentTimeMillis()
        val before = lastPositionSec
        val playing = MprisModel.playbackStatus(now) == "Playing"
        // A seek asked for over the bus is always reported, however small, once the player has
        // got there (seeks land asynchronously) or after a few seconds at most, and whether or
        // not there was a sample before it. Other seeks are reported when the position jumps
        // from where it should be.
        val asked = askedSeek.get()
        val signal = if (asked != null && asked.fromSec == null && !asked.targetSec.isNaN() &&
            at - asked.atMs < MprisModel.ASKED_SEEK_TIMEOUT_MS
        ) {
            // No position when it was asked: this first sample is its start, and the seek is
            // reported once the position moves on from it toward the target.
            val from = MprisModel.startFromSample(position, at - asked.atMs, playing, now.rate)
            askedSeek.compareAndSet(asked, AskedSeek(from, asked.targetSec, asked.atMs))
            false
        } else if (asked != null) {
            MprisModel.askedSeekDue(asked.fromSec, asked.targetSec, position, at - asked.atMs, playing, now.rate)
                .also { due -> if (due) askedSeek.compareAndSet(asked, null) }
        } else {
            before != null && MprisModel.isSeek(before, position, at - lastPositionAtMs, playing, now.rate)
        }
        if (signal) {
            bus.signal(MediaPlayer2Player.Seeked(MprisModel.OBJECT_PATH, MprisModel.micros(position)))
        }
        lastPositionSec = position
        lastPositionAtMs = at
    }

    /** The bus with the name taken and the object exported; null when there's none to be had. */
    private fun connect(): Bus? {
        bus?.takeIf { it.connection.isConnected }?.let { return it }
        bus?.let { runCatching { it.connection.close() } }
        bus = null
        published = emptyMap()
        if (gaveUp) return null
        if (System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank() && System.getenv("XDG_RUNTIME_DIR").isNullOrBlank()) {
            gaveUp = true
            report("MPRIS unavailable: no session bus", null)
            return null
        }
        return try {
            val connection = DBusConnectionBuilder.forSessionBus().withShared(false).build()
            try {
                connection.exportObject(MprisModel.OBJECT_PATH, MprisObject)
                connection.requestBusName(MprisModel.BUS_NAME)
            } catch (e: Exception) {
                runCatching { connection.close() }
                throw e
            }
            Bus(connection).also { bus = it }
        } catch (e: Throwable) {
            gaveUp = true
            report("MPRIS unavailable", e)
            null
        }
    }

    /** Takes the entry away: the name goes, so the desktop drops it. */
    private fun clear() {
        current = null
        val old = bus ?: return
        bus = null
        published = emptyMap()
        lastPositionSec = null
        runCatching { old.connection.releaseBusName(MprisModel.BUS_NAME) }
        runCatching { old.connection.unExportObject(MprisModel.OBJECT_PATH) }
        runCatching { old.connection.close() }
    }

    private fun report(what: String, e: Throwable?) {
        if (reportedFailure) return
        reportedFailure = true
        System.err.println("Fetch: $what${e?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()}")
    }

    private class Bus(val connection: DBusConnection) {
        fun signal(signal: org.freedesktop.dbus.messages.DBusSignal) {
            runCatching { connection.sendMessage(signal) }.onFailure { report("MPRIS signal failed", it) }
        }
    }

    // --- Values as D-Bus variants ---

    internal fun variants(values: Map<String, Any>): Map<String, Variant<*>> =
        values.mapValues { (name, value) -> variant(name, value) }

    private fun variant(name: String, value: Any): Variant<*> = when {
        name == "Metadata" -> {
            @Suppress("UNCHECKED_CAST")
            val metadata = (value as Map<String, Any>).mapValues { (key, v) ->
                if (key == "mpris:trackid") Variant(DBusPath(v as String)) else variant(key, v)
            }
            Variant(metadata, "a{sv}")
        }
        value is List<*> -> Variant(value.map { it.toString() }.toTypedArray())
        else -> Variant(value)
    }

    // --- The exported object; D-Bus calls arrive on dbus-java's threads ---

    private object MprisObject : MediaPlayer2, MediaPlayer2Player, Properties {
        override fun getObjectPath(): String = MprisModel.OBJECT_PATH

        private fun controls(): MprisControls? = current?.controls

        override fun Raise() = com.fetch.desktop.deeplink.DeepLinks.onArrive()
        override fun Quit() {}

        override fun Next() { controls()?.takeIf { current?.now?.canGoNext == true }?.next() }
        override fun Previous() {}
        override fun Pause() { controls()?.pause() }
        override fun PlayPause() { controls()?.playPause() }
        override fun Stop() { controls()?.stop() }
        override fun Play() { controls()?.play() }

        override fun Seek(Offset: Long) {
            val handle = current ?: return
            if (!MprisModel.canSeek(handle.now)) return
            val from = handle.controls.positionSec().takeIf { it.isFinite() }
            handle.controls.seekBy(Offset / 1_000_000.0)
            // Without a known start there's no target to wait for: reported at the timeout.
            if (from != null) askSeek(from, from + Offset / 1_000_000.0) else askSeek(null, Double.NaN)
        }

        override fun SetPosition(TrackId: DBusPath, Position: Long) {
            val handle = current ?: return
            val to = MprisModel.setPositionTarget(TrackId.path, handle.now, Position) ?: return
            val from = handle.controls.positionSec().takeIf { it.isFinite() }
            handle.controls.seekTo(to)
            askSeek(from, to)
        }

        override fun OpenUri(Uri: String) {}

        override fun <A : Any?> Get(interfaceName: String, propertyName: String): A {
            val value = all(interfaceName)[propertyName]
                ?: throw org.freedesktop.dbus.exceptions.DBusExecutionException("No property $propertyName on $interfaceName")
            @Suppress("UNCHECKED_CAST")
            return value as A
        }

        override fun GetAll(interfaceName: String): Map<String, Variant<*>> = all(interfaceName)

        override fun <A : Any?> Set(interfaceName: String, propertyName: String, value: A) {
            if (interfaceName != MprisModel.PLAYER_INTERFACE || propertyName != "Volume") return
            val raw = (value as? Variant<*>)?.value ?: value
            val volume = (raw as? Number)?.toDouble() ?: return
            controls()?.setVolume(volume.coerceAtLeast(0.0))
        }

        private fun all(interfaceName: String): Map<String, Variant<*>> {
            val handle = current
            return when (interfaceName) {
                MprisModel.ROOT_INTERFACE -> variants(MprisModel.rootProperties())
                MprisModel.PLAYER_INTERFACE -> {
                    val now = handle?.now
                    val position = handle?.controls?.let { runCatching { it.positionSec() }.getOrNull() } ?: 0.0
                    variants(MprisModel.playerProperties(now)) + ("Position" to Variant(MprisModel.micros(position)))
                }
                else -> emptyMap()
            }
        }
    }
}
