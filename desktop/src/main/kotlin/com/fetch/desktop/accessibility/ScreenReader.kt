package com.fetch.desktop.accessibility

import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.Properties
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.accessibility.Accessible
import javax.accessibility.AccessibleContext
import kotlin.concurrent.thread

/**
 * Lets a screen reader (Orca) read the app. Java on Linux has no bridge to AT-SPI of its own, so
 * the app bundles GNOME's java-atk-wrapper (scripts/rebuild_atk_wrapper.sh) and loads it here,
 * before the first window opens, which is the only time it can.
 *
 * Only while the desktop says assistive technology is in use: it adds work to every change on
 * screen, and native code nobody else needs. `FETCH_SCREEN_READER=1` or `0` overrules the desktop.
 */
object ScreenReader {
    private const val WRAPPER = "org.GNOME.Accessibility.AtkWrapper"
    private const val BUS = "org.a11y.Bus"
    private const val PATH = "/org/a11y/bus"
    private const val STATUS = "org.a11y.Status"

    /** The longest starting up waits for the desktop's answer. */
    private const val TIMEOUT_MS = 1_500L

    /** Whether the bridge is loaded. */
    @Volatile var connected = false
        private set

    /** The bridge's call that has the reader say something; null while it isn't loaded. */
    @Volatile private var say: ((AccessibleContext, String) -> Unit)? = null

    /**
     * Has the reader say [text], for a message that appears without the focus going to it: a note
     * over the player, a wrong PIN. Nothing happens without a reader, while another app has the
     * keyboard, or where the system's ATK is older than 2.46 and has no way to say it.
     */
    fun announce(text: String) {
        val say = say ?: return
        if (text.isBlank()) return
        EventQueue.invokeLater {
            val window = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusedWindow as? Accessible
            window?.accessibleContext?.let { runCatching { say(it, text.trim()) } }
        }
    }

    /** Asks the desktop, off the main thread; give the answer to [connect]. */
    fun ask(): CompletableFuture<Boolean> {
        val answer = CompletableFuture<Boolean>()
        thread(name = "fetch-screen-reader", isDaemon = true) {
            answer.complete(wanted(System.getenv("FETCH_SCREEN_READER")) { inUse() })
        }
        return answer
    }

    /** Loads the bridge when [answer] is yes. Never throws: without it the app only stays silent. */
    fun connect(answer: CompletableFuture<Boolean>) {
        val wanted = runCatching { answer.get(TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!wanted) return
        val library = library(System.getProperty("compose.application.resources.dir")) ?: return report("its library isn't in this build", null)
        try {
            System.setProperty("fetch.atk.library", library.absolutePath)
            val wrapper = Class.forName(WRAPPER)
            wrapper.getDeclaredConstructor().newInstance()
            val create = wrapper.getMethod("getInstance", AccessibleContext::class.java)
            val dispatch = wrapper.getMethod("dispatchFocusEvent", Any::class.java)
            EventQueue.invokeLater {
                FocusAnnouncer { control ->
                    // The bridge knows only the parents already asked about, and Orca drops a
                    // control it can't follow up to the window.
                    generateSequence(control.accessibleParent?.accessibleContext) { it.accessibleParent?.accessibleContext }
                        .forEach { create.invoke(null, it) }
                    dispatch.invoke(null, control)
                }.start()
            }
            val announce = wrapper.getMethod("announce", AccessibleContext::class.java, ByteArray::class.java)
            say = { window, text -> announce.invoke(null, window, text.toByteArray()) }
            connected = true
        } catch (e: Throwable) {
            // ATK's own libraries missing from the system, say.
            report("it didn't load", e)
        }
    }

    internal fun wanted(override: String?, inUse: () -> Boolean): Boolean = when (override?.trim()) {
        "1" -> true
        "0" -> false
        else -> inUse()
    }

    internal fun library(resources: String?): File? =
        resources?.let { File(it, "libatk-wrapper.so") }?.takeIf { it.isFile }

    /** Orca sets both flags; other assistive tools set only the first. False without a bus to ask. */
    private fun inUse(): Boolean = runCatching {
        DBusConnectionBuilder.forSessionBus().withShared(false).build().use { bus ->
            // Asking would start the service, so only when something already has.
            val running = bus.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java).NameHasOwner(BUS)
            running && (bus.flag("IsEnabled") || bus.flag("ScreenReaderEnabled"))
        }
    }.getOrDefault(false)

    private fun DBusConnection.flag(name: String): Boolean =
        runCatching { getRemoteObject(BUS, PATH, Properties::class.java).Get<Any?>(STATUS, name) as? Boolean }.getOrNull() ?: false

    private fun report(why: String, e: Throwable?) {
        val cause = generateSequence(e) { it.cause }.lastOrNull()
        System.err.println("Fetch: no screen reader support, $why${cause?.let { " (${it.javaClass.simpleName}: ${it.message})" }.orEmpty()}")
    }
}
