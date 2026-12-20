package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceAccount
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupTest {

    private val androidBackup = """
        {"format":"fetch-backup","version":2,"exportedAt":1,"includesAddons":true,"profiles":[
          {"format":"fetch-profile","version":2,"profile":{"name":"Living room"},
           "settings":{"layout_settings":{"hero_enabled":false}},
           "watched":[{"contentId":"tt2","contentType":"movie","title":"Two","watchedAt":5}],
           "progress":{"tt1":{"contentId":"tt1","contentType":"movie","name":"One","videoId":"tt1","position":600000,"duration":6000000,"lastWatched":10}},
           "primary":true,
           "addons":{"urls":["https://a.example/manifest.json"],"enabled":{},"names":{}}},
          {"format":"fetch-profile","version":2,"profile":{"name":"Guest"},"primary":false}
        ],"leftOut":[]}
    """.trimIndent()

    private fun kit(scope: TestScope, files: MemoryFiles) = FetchKit(
        AddonClient(AddonTransport { AddonHttpResponse(404, "") }), scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
    )

    @Test
    fun `an Android TV backup restores into the main profile and leaves out one this Apple TV lacks`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = kit(scope, files)
        var summary: BackupRestoreSummary? = null
        kit.restoreBackup(androidBackup) { result, error -> assertNull(error); summary = result }
        scope.testScheduler.advanceUntilIdle()

        assertTrue(summary!!.ok)
        assertEquals(listOf("Living room"), summary!!.restored)
        assertEquals(listOf("Guest"), summary!!.skipped)
        assertTrue(summary!!.changedOpenProfile)
        assertEquals(listOf("tt1"), kit.continueWatching().map { it.contentId })
        assertTrue("https://a.example/manifest.json" in files.values.getValue(DeviceAccount.ADDONS))
        // Unpaired, the Apple TV uses no synced settings: they aren't restored, and the message says so.
        assertTrue(files.values[DeviceAccount.SETTINGS]?.contains("hero_enabled") != true)
        assertTrue("Sign in, then restore again" in summary!!.message)
    }

    @Test
    fun `a backup saved here is the Android TV's file and restores here`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = kit(scope, files)
        kit.restoreBackup(androidBackup) { _, _ -> }
        scope.testScheduler.advanceUntilIdle()

        var saved: BackupFile? = null
        kit.exportBackup("""{"addons":false}""") { result, error -> assertNull(error); saved = result }
        scope.testScheduler.advanceUntilIdle()
        val document = Json.parseToJsonElement(saved!!.json).jsonObject
        assertEquals("fetch-backup", document["format"]!!.jsonPrimitive.content)
        val profile = document["profiles"]!!.jsonArray.single().jsonObject
        assertEquals(setOf("tt1"), profile["progress"]!!.jsonObject.keys)
        assertNull(profile["addons"])

        val otherScope = TestScope()
        val other = kit(otherScope, MemoryFiles())
        var summary: BackupRestoreSummary? = null
        other.restoreBackup(saved!!.json) { result, error -> assertNull(error); summary = result }
        otherScope.testScheduler.advanceUntilIdle()
        assertTrue(summary!!.ok)
        assertEquals(listOf("tt1"), other.continueWatching().map { it.contentId })
    }

    @Test
    fun `a file that isn't a backup is refused with the Android TV's words`() {
        val scope = TestScope()
        val kit = kit(scope, MemoryFiles())
        var message: String? = null
        kit.restoreBackup("""{"format":"fetch-profile"}""") { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(BackupMessages.NOT_A_BACKUP, message)
    }
}
