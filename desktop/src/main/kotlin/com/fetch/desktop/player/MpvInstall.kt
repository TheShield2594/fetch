package com.fetch.desktop.player

import java.io.File

/** How to install mpv on this distribution, read from /etc/os-release. */
object MpvInstall {

    private val osRelease: String? by lazy {
        listOf("/etc/os-release", "/usr/lib/os-release").firstNotNullOfOrNull { path ->
            runCatching { File(path).readText() }.getOrNull()
        }
    }

    /** "sudo apt install mpv" and the like; a general hint when the distribution isn't known. */
    fun command(): String = commandFor(osRelease)

    internal fun commandFor(osRelease: String?): String {
        val ids = osRelease.orEmpty().lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("ID=") || it.startsWith("ID_LIKE=") }
            .flatMap { it.substringAfter('=').trim('"', '\'').lowercase().split(' ') }
            .filter { it.isNotBlank() }
            .toList()
        return when {
            ids.any { it == "debian" || it == "ubuntu" } -> "sudo apt install mpv"
            ids.any { it == "fedora" || it == "rhel" || it == "centos" } -> "sudo dnf install mpv"
            ids.any { it == "arch" } -> "sudo pacman -S mpv"
            ids.any { it.startsWith("opensuse") || it == "suse" } -> "sudo zypper install mpv"
            else -> "from your distribution's packages, or flatpak install flathub ${ExternalPlayer.FLATPAK_ID}"
        }
    }
}
