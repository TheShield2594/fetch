package com.fetch.desktop

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * System notifications through `notify-send` (libnotify), which every mainstream Linux desktop
 * answers. Missing tool or no notification daemon: nothing happens, the in-app banner still shows.
 */
object DesktopNotification {
    /**
     * "Fetch X is available", with how to get it and an "Open Fetch" button (libnotify 0.7.9 and
     * later) that brings the window forward with the update banner. [onOpen] runs on that click.
     */
    fun updateAvailable(update: AvailableUpdate, onOpen: () -> Unit = { com.fetch.desktop.deeplink.DeepLinks.onArrive() }) {
        val body = when {
            update.repo != null -> "Install it from Fetch, or with: ${update.repo.upgradeCommand}"
            else -> listOfNotNull(update.notes, "Open Fetch to install it.").joinToString("\n")
        }
        val title = "Fetch ${update.version} is available"
        // --wait keeps notify-send running until the notification closes, so off this thread.
        thread(name = "fetch-update-notification", isDaemon = true) {
            if (!sendWithAction(title, body, ACTION_OPEN, "Open Fetch", onOpen)) send(title, body)
        }
    }

    private const val ACTION_OPEN = "open"

    /**
     * A notification with one button; [onAction] runs when it's clicked. False when this
     * notify-send has no --action (older libnotify), so the caller sends a plain one instead.
     */
    fun sendWithAction(title: String, body: String, action: String, label: String, onAction: () -> Unit): Boolean = runCatching {
        val command = buildList {
            add("notify-send")
            add("--app-name=Fetch")
            icon()?.let { add("--icon=$it") }
            add("--action=$action=$label")
            add("--wait")
            add(title)
            add(body)
        }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(1, TimeUnit.HOURS)) process.destroyForcibly()
        when {
            process.exitValue() != 0 && output.contains("action", ignoreCase = true) -> false
            output.lines().any { it.trim() == action } -> { onAction(); true }
            else -> true
        }
    }.getOrDefault(false)

    fun send(title: String, body: String) {
        val command = buildList {
            add("notify-send")
            add("--app-name=Fetch")
            icon()?.let { add("--icon=$it") }
            add(title)
            add(body)
        }
        runCatching {
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    /** The packaged icon (jpackage puts it beside the runtime, in /opt/fetch/lib), if there is one. */
    private fun icon(): String? {
        val home = System.getProperty("java.home") ?: return null
        return File(home).parentFile?.resolve("fetch.png")?.takeIf { it.isFile }?.path
    }
}
