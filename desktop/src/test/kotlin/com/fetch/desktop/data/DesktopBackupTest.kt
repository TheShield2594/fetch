package com.fetch.desktop.data

import com.fetch.desktop.parental.ParentalTitle
import com.fetch.desktop.parental.ProfileTitleLists
import com.fetch.desktop.sync.SyncSettingsBlob
import com.fetch.desktop.sync.applyTo
import com.fetch.desktop.ui.restoreMessage
import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.data.backup.BackupProfile
import com.fetch.tv.data.backup.TvBackupFormat
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.website.device.DeviceAddon
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopBackupTest {
    private val main = DesktopProfile(DesktopProfile.PRIMARY_ID, "Main", "#112233")
    private val kid = DesktopProfile(2, "Kid", "#445566", usesPrimaryAddons = false, avatarId = "fetch:fox")

    private fun data(
        settings: DesktopSettings = DesktopSettings(), library: List<LibraryEntry> = emptyList(),
        lists: ProfileTitleLists = ProfileTitleLists.Empty, progress: ProgressFile = ProgressFile()
    ) = DesktopBackup.ProfileData(
        settings, StreamBadgeSettings(), progress, library,
        listOf("https://a.example", "https://b.example"), setOf("https://b.example"), lists
    )

    private fun saved(profile: DesktopProfile, data: DesktopBackup.ProfileData, addons: Boolean = true): JsonObject =
        TvBackupFormat.write(listOf(DesktopBackup.toBackup(profile, data)), addons, emptyList(), now = 5)

    private fun roundTrip(profile: DesktopProfile, data: DesktopBackup.ProfileData, addons: Boolean = true): BackupProfile =
        TvBackupFormat.read(Json.parseToJsonElement(saved(profile, data, addons).toString()).jsonObject).profiles.single()

    @Test
    fun `settings, library, watched marks and addons come back`() {
        val settings = DesktopSettings(theme = "CUSTOM", showUnairedNextUp = false, tmdbApiKey = "secret-key")
        val entry = LibraryEntry("tt1", "movie", "Film", posterShape = "landscape", genres = listOf("Drama"), addedAt = 7)
        val document = saved(kid, data(settings, listOf(entry), progress = ProgressFile(watched = listOf("tt2:1:3"))))
        assertFalse("an API key is never in a backup", "secret-key" in document.toString())
        // The TV reads the shape by its enum's name.
        val item = document["profiles"]!!.jsonArray[0].jsonObject["library"]!!.jsonArray[0].jsonObject
        assertEquals("LANDSCAPE", item["posterShape"]!!.jsonPrimitive.content)

        val back = TvBackupFormat.read(document).profiles.single()
        assertEquals("Kid", back.name)
        assertEquals("fetch:fox", back.avatarId)
        assertEquals(listOf(entry), DesktopBackup.mergeLibrary(emptyList(), back.library))
        assertEquals(listOf("tt2:1:3"), back.progress.watched)
        val restored = SyncSettingsBlob.sharedSettings(JsonObject(mapOf("features" to back.settings!!))).applyTo(DesktopSettings(tmdbApiKey = "mine"))
        assertEquals("CUSTOM", restored.theme)
        assertFalse(restored.showUnairedNextUp)
        assertEquals("mine", restored.tmdbApiKey)
        assertEquals(listOf("https://a.example", "https://b.example") to setOf("https://b.example"), DesktopBackup.addonList(back.addons!!))
        assertNull(roundTrip(kid, data(), addons = false).addons)
    }

    @Test
    fun `a library is added to, and an item that can't be read is left out`() {
        val here = LibraryEntry("tt1", "movie", "Mine", addedAt = 1)
        val items = Json.parseToJsonElement(
            """[{"id":"tt1","type":"movie","name":"Theirs","posterShape":"POSTER"},{"name":"broken"},{"id":"tt2","type":"series","name":"Show","posterShape":"POSTER","addedAt":3}]"""
        ) as JsonArray
        assertEquals(listOf(here, LibraryEntry("tt2", "series", "Show", addedAt = 3)), DesktopBackup.mergeLibrary(listOf(here), items))
    }

    @Test
    fun `a TV's addon links are listed as this computer keeps them`() {
        val (urls, off) = DesktopBackup.addonList(
            listOf(DeviceAddon("https://a.example/manifest.json"), DeviceAddon("https://b.example/x/manifest.json", enabled = false), DeviceAddon("https://a.example"))
        )
        assertEquals(listOf("https://a.example", "https://b.example/x"), urls)
        assertEquals(setOf("https://b.example/x"), off)
    }

    @Test
    fun `a kids profile comes back with its limits, and one here is never loosened`() {
        val rules = KidsRules(autoplayEpisodeCap = null, approvedTitlesOnly = true, approvedTitles = listOf(ApprovedTitle(listOf("tt9"), "movie", "Ok")))
        val limited = kid.copy(limits = KidsLimits.copy(dailyMinutes = 60, kidsProfile = true), kidsRules = rules)
        val hidden = ParentalTitle(listOf("tt5"), "movie", "No")
        val back = roundTrip(limited, data(lists = ProfileTitleLists(hidden = listOf(hidden))))
        assertEquals("no cap is not the default cap", JsonNull, back.parental!!["kidsRules"]!!.jsonObject["autoplayEpisodeCap"])
        val fresh = DesktopBackup.withParental(kid, back.parental)
        assertEquals(limited.limits, fresh.limits)
        assertEquals(rules, fresh.kidsRules)
        val lists = DesktopBackup.withTitleLists(ProfileTitleLists.Empty, back.parental, withAllowed = true)
        assertEquals(listOf(hidden), lists.hidden)
        assertEquals(listOf("tt9"), lists.allowed.single().ids)

        val strict = kid.copy(limits = ProfileLimits(maxRating = "YOUNG_KIDS"), kidsRules = KidsRules())
        assertEquals(strict, DesktopBackup.withParental(strict, back.parental))
        assertTrue(DesktopBackup.withTitleLists(ProfileTitleLists.Empty, back.parental, withAllowed = false).allowed.isEmpty())
        // A profile without limits says nothing of them.
        assertNull(roundTrip(kid, data()).parental)
    }

    @Test
    fun `a profile with a PIN needs it, or the main profile's`() {
        val locked = kid.copy(pinHash = "x")
        assertTrue(DesktopBackup.mayUse(kid, main, main))
        assertFalse(DesktopBackup.mayUse(locked, main, main))
        val lockedMain = main.copy(pinHash = "y")
        assertTrue(DesktopBackup.mayUse(locked, lockedMain, lockedMain))
        assertTrue(DesktopBackup.mayUse(locked, locked, main))
    }

    @Test
    fun `the message says what was left out`() {
        val text = restoreMessage(RestoreReport(restored = listOf("Main", "Kid"), skipped = listOf("Guest"), unreadable = 1))
        assertTrue(text, text.startsWith("Restored Main, Kid."))
        assertTrue(text, "Guest" in text)
        assertEquals("Couldn’t restore the backup.", restoreMessage(RestoreReport()))
    }
}
