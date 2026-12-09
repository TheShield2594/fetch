package com.fetch.desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MpvInstallTest {

    @Test
    fun `ubuntu and its relatives use apt`() {
        assertEquals("sudo apt install mpv", MpvInstall.commandFor("NAME=\"Ubuntu\"\nID=ubuntu\nID_LIKE=debian\n"))
        assertEquals("sudo apt install mpv", MpvInstall.commandFor("ID=linuxmint\nID_LIKE=\"ubuntu debian\"\n"))
    }

    @Test
    fun `other families use their own package manager`() {
        assertEquals("sudo dnf install mpv", MpvInstall.commandFor("ID=fedora\n"))
        assertEquals("sudo pacman -S mpv", MpvInstall.commandFor("ID=endeavouros\nID_LIKE=arch\n"))
        assertEquals("sudo zypper install mpv", MpvInstall.commandFor("ID=\"opensuse-tumbleweed\"\nID_LIKE=\"opensuse suse\"\n"))
    }

    @Test
    fun `an unknown distribution gets a general hint`() {
        assertTrue("flatpak install flathub io.mpv.Mpv" in MpvInstall.commandFor("ID=gentoo\n"))
        assertTrue("flatpak" in MpvInstall.commandFor(null))
    }
}
