package com.fetch.desktop

import com.fetch.desktop.data.DesktopProfile
import com.fetch.desktop.data.JsonFile
import com.fetch.desktop.data.ProfilesFile
import com.fetch.desktop.data.addonsDir
import com.fetch.desktop.data.profileDir
import com.fetch.desktop.data.profilesFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfilesStateTest {

    private val me = DesktopProfile(1, "Me", "#E53935")
    private val kid = DesktopProfile(2, "Kid", "#1E88E5", usesPrimaryAddons = false)

    @Test
    fun `one profile never asks`() {
        assertEquals(me, ProfilesState.initialProfile(ProfilesFile(listOf(me), rememberLastProfile = false)))
    }

    @Test
    fun `several profiles open the last one, or ask when remembering is off`() {
        assertEquals(kid, ProfilesState.initialProfile(ProfilesFile(listOf(me, kid), lastProfileId = 2)))
        assertNull(ProfilesState.initialProfile(ProfilesFile(listOf(me, kid), lastProfileId = 2, rememberLastProfile = false)))
    }

    @Test
    fun `the main profile keeps the old files, others get their own folder`() {
        val root = File("/cfg")
        assertEquals(root, profileDir(me, root))
        assertEquals(File(root, "profiles/2"), profileDir(kid, root))
        assertEquals(File(root, "profiles/2"), addonsDir(kid, root))
        assertEquals(root, addonsDir(kid.copy(usesPrimaryAddons = true), root))
    }

    @Test
    fun `deleting a profile removes its files but never the main profile`() {
        val root = Files.createTempDirectory("profiles").toFile()
        val state = ProfilesState(JsonFile(File(root, "profiles.json"), ProfilesFile.serializer()) { ProfilesFile() }, root)
        val added = state.add("Kid")!!
        File(profileDir(added, root), "library.json").apply { parentFile.mkdirs(); writeText("{}") }
        state.delete(added)
        assertFalse(profileDir(added, root).exists())
        state.delete(state.profiles.first())
        assertEquals(1, state.profiles.size)
        assertTrue(File(root, "profiles.json").exists())
    }

    @Test
    fun `a profile the account deleted or replaced leaves its files, never the main one's, and an open one goes back to the picker`() {
        val root = Files.createTempDirectory("profiles").toFile()
        val state = ProfilesState(JsonFile(File(root, "profiles.json"), ProfilesFile.serializer()) { ProfilesFile() }, root)
        val added = state.add("Kid")!!
        val history = File(profileDir(added, root), "progress.json").apply { parentFile.mkdirs(); writeText("{}") }
        val mainFile = File(root, "settings.json").apply { writeText("{}") }
        state.select(added)

        assertTrue(state.clearData(listOf(state.primary, added)))

        assertFalse(history.exists())
        assertTrue(mainFile.exists())
        assertNull(state.active)
    }

    @Test
    fun `six profiles at most, as the TV allows, reusing freed ids`() {
        val root = Files.createTempDirectory("profiles").toFile()
        val state = ProfilesState(JsonFile(File(root, "profiles.json"), ProfilesFile.serializer()) { ProfilesFile() }, root)
        val added = (1..5).map { state.add("P$it")!! }
        assertEquals(listOf(2, 3, 4, 5, 6), added.map { it.id })
        assertNull("a seventh is refused", state.add("Too many"))
        state.delete(added[1])
        assertEquals(3, state.add("Again")!!.id)
    }

    @Test
    fun `profiles without limits ask for the main PIN only while the lock is on and it applies`() {
        val main = DesktopProfile(1, "Parent", "#111111", pinHash = "hash")
        val kid = DesktopProfile(2, "Kid", "#222222", limits = com.fetch.desktop.data.KidsLimits)
        val guest = DesktopProfile(3, "Guest", "#333333")
        val off = ProfilesFile(listOf(main, kid, guest))
        assertFalse(off.needsParentPinToOpen(guest))

        val on = off.copy(lockUnrestrictedProfiles = true)
        assertTrue(on.needsParentPinToOpen(guest))
        assertFalse("restricted profiles open as before", on.needsParentPinToOpen(kid))
        assertFalse("the main profile never does", on.needsParentPinToOpen(main))
        assertFalse("not without a main PIN", on.copy(profiles = listOf(main.copy(pinHash = null), kid, guest)).needsParentPinToOpen(guest))
        assertFalse("not while no profile has limits", on.copy(profiles = listOf(main, guest)).needsParentPinToOpen(guest))
        assertEquals(listOf(guest), on.unlockedUnrestricted(except = kid))
    }

    @Test
    fun `a profile behind the main PIN isn't opened at start-up`() {
        val file = ProfilesFile(
            listOf(
                DesktopProfile(1, "Parent", "#111111", pinHash = "hash"),
                DesktopProfile(2, "Kid", "#222222", limits = com.fetch.desktop.data.KidsLimits),
                DesktopProfile(3, "Guest", "#333333")
            ),
            lastProfileId = 3,
            lockUnrestrictedProfiles = true
        )
        assertNull(ProfilesState.initialProfile(file))
        assertEquals(3, ProfilesState.initialProfile(file.copy(lockUnrestrictedProfiles = false))?.id)
    }

    @Test
    fun `unreadable profiles ask at start-up, say so, and are moved aside rather than written over`() {
        val root = Files.createTempDirectory("profiles").toFile()
        val saved = File(root, "profiles.json").apply { writeText("{broken") }
        val state = ProfilesState(profilesFile(root), root)

        assertNull("the stand-in profile has no PIN", state.active)
        assertEquals(ProfilesState.UNREADABLE, state.problem)
        assertEquals("untouched until something changes", "{broken", saved.readText())

        state.select(state.primary)
        state.add("Kid")
        assertEquals("{broken", File(root, "profiles.json.unreadable").readText())
        val reopened = ProfilesState(profilesFile(root), root)
        assertEquals(2, reopened.profiles.size)
        assertNull(reopened.problem)
    }

    @Test
    fun `a PIN that couldn't be saved says so every time`() {
        val root = Files.createTempDirectory("profiles").toFile()
        val state = ProfilesState(profilesFile(File(root, "blocked").apply { writeText("a file, not a folder") }), root)
        state.setPin(state.primary, "1234")
        assertTrue(state.takeProblem()!!.startsWith("Couldn't save the profiles"))
        assertNull(state.problem)
        state.setPin(state.primary, "5678")
        assertTrue(state.problem!!.startsWith("Couldn't save the profiles"))
    }

    @Test
    fun `a failure that repeats keeps the other warnings`() {
        val root = Files.createTempDirectory("profiles").toFile()
        File(root, "parental-titles.json").writeText("{broken")
        val state = ProfilesState(profilesFile(File(root, "blocked").apply { writeText("a file, not a folder") }), root)
        state.setPin(state.primary, "1234")
        val both = state.problem!!
        assertTrue(both, "Couldn't read the hidden and allowed titles" in both && "Couldn't save the profiles" in both)
        state.setPin(state.primary, "5678")
        assertEquals(both, state.problem)
    }

    @Test
    fun `unreadable title lists are reported`() {
        val root = Files.createTempDirectory("profiles").toFile()
        File(root, "parental-titles.json").writeText("{broken")
        val state = ProfilesState(profilesFile(root), root)
        assertTrue(state.problem!!.startsWith("Couldn't read the hidden and allowed titles"))
        assertEquals("the profiles themselves are fine", state.primary, state.active)
    }
}
